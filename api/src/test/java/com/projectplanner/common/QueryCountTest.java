package com.projectplanner.common;

import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.LargeOrganisation;
import com.projectplanner.support.LargeOrganisation.Org;
import com.projectplanner.task.Task;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.hamcrest.Matcher;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;

/**
 * How many statements an endpoint sends, on an organisation of fifty projects with a thousand
 * tasks and twenty thousand entries on one of them. The bounds are what the endpoints send
 * today, and none of them depends on how many projects, tasks, entries, people or weeks there
 * are. Counting is exact and does not depend on the machine, where a timing would. A change
 * that loads something per row shows up here as a count over its bound.
 * <p>
 * Every signed-in request also sends one statement of its own before the endpoint runs: the
 * session check in {@code CurrentUser.id()}, which reads the account's token version. The
 * bounds below include it, so twelve for the project list is eleven of the endpoint's own
 * plus that one.
 */
@QuarkusTest
class QueryCountTest {

    @Inject
    SessionFactory sessionFactory;

    private Org org;

    @BeforeEach
    void organisation() {
        org = LargeOrganisation.get();
    }

    /** The statements one request sends, after a first request that warms up what is cached. */
    private long statements(Account who, Function<RequestSpecification, io.restassured.response.Response> request) {
        request.apply(who.as()).then().statusCode(anyOf2xx());
        Statistics statistics = sessionFactory.getStatistics();
        statistics.clear();
        request.apply(who.as()).then().statusCode(anyOf2xx());
        return statistics.getPrepareStatementCount();
    }

    private static Matcher<Integer> anyOf2xx() {
        return both(greaterThanOrEqualTo(200)).and(lessThan(300));
    }

    private String orgPath(String rest) {
        return "/api/orgs/" + org.owner().orgId() + rest;
    }

    @Test
    void theProjectListIsTwelveStatementsForEveryRole() {
        // The roadmap's target was under ten. The projects, the organisation, the clients, the tasks
        // of all projects, the rates (three), the holidays, the time of all projects, their expenses
        // (one grouped query, new with item 42) and, for the count of schedule issues, the links of all
        // projects, besides the caller and the session check.
        for (Account who : java.util.List.of(org.owner(), org.members().getFirst(), org.clientViewer())) {
            assertThat(statements(who, r -> r.get(orgPath("/projects")))).isLessThanOrEqualTo(12);
        }
        assertThat(statements(org.owner(), r -> r.get(orgPath("/projects/options")))).isLessThanOrEqualTo(4);
    }

    @Test
    void anApiTokenCostsAsMuchAsALogin() {
        // Looking the token up takes the place of the session check. When it was last used is
        // written by the first request, and then not again for an hour.
        Account owner = org.owner();
        String token = owner.as().body(Map.of("name", "Counting", "readOnly", true, "expiresInDays", 30))
                .post("/api/me/tokens").then().statusCode(201).extract().path("token");
        Account script = new Account(token, owner.userId(), owner.email(), owner.handle(), owner.orgId());
        assertThat(statements(script, r -> r.get(orgPath("/projects"))))
                .isEqualTo(statements(owner, r -> r.get(orgPath("/projects"))));
    }

    @Test
    void thePortfolioDoesNotGrowWithTheProjects() {
        // The session check, the caller, the projects, their tasks (once, for the health and for the
        // dates), the organisation, the rates (three), the holidays, the time, the expenses and the clients.
        // With a lead on any of them one more, as in the list.
        for (Account who : java.util.List.of(org.owner(), org.members().getFirst(), org.clientViewer())) {
            assertThat(statements(who, r -> r.get(orgPath("/portfolio")))).isLessThanOrEqualTo(12);
        }
        Account small = Api.signup("Pia Small");
        Api.createProject(small, "ONE", Api.createClient(small, "Small client"));
        assertThat(statements(small, r -> r.get("/api/orgs/" + small.orgId() + "/portfolio")))
                .isEqualTo(statements(org.owner(), r -> r.get(orgPath("/portfolio"))));
    }

    @Test
    void theDashboardDoesNotGrowWithTheProjects() {
        // 24 since the missing timesheets count capacity per week: the time off of last week is one more.
        // 25 since the expenses of the active projects count as spent: one grouped query.
        // 26 with the checklists of the tasks it shows, counted in one query for all of them.
        // 27 with their labels, likewise.
        assertThat(statements(org.owner(), r -> r.get(orgPath("/dashboard")))).isLessThanOrEqualTo(27);
    }

    @Test
    void theTasksOfAProjectAreAsManyStatementsAsOneTask() {
        // The session check, the project, the membership and the tasks, then for all thousand together the
        // links, the subtasks, the checklists, the time, the people and the labels.
        QuarkusTransaction.requiringNew().run(() -> Task.getEntityManager().createNativeQuery("""
                insert into checklist_items (task_id, text, done, position)
                select t.id, 'Step ' || x, mod(x, 2) = 0, x from tasks t join system_range(1, 3) as r (x) on true
                where t.project_id = :project and not exists (select 1 from checklist_items i where i.task_id = t.id)""")
                .setParameter("project", org.bigProjectId()).executeUpdate());
        String path = "/api/projects/" + org.bigProjectId() + "/tasks";
        org.owner().as().get(path).then().statusCode(200).body("[0].checklistDone", equalTo(1)).body("[0].checklistTotal", equalTo(3));
        assertThat(statements(org.owner(), r -> r.get(path))).isLessThanOrEqualTo(10);
        assertThat(statements(org.owner(), r -> r.get("/api/tasks/" + org.bigProjectTaskId()))).isLessThanOrEqualTo(10);
    }

    @Test
    void theLabelsOfAllTasksOfAProjectAreOneStatement() {
        // The session check, the project, the membership, the tasks, their links, subtasks, checklists, time,
        // assignees and labels: the same for a thousand tasks as for three with a label each.
        long large = statements(org.owner(), r -> r.get("/api/projects/" + org.bigProjectId() + "/tasks"));
        assertThat(large).isLessThanOrEqualTo(10);

        Account owner = Api.signup("Lou Label");
        long projectId = Api.createProject(owner, "LABELQ");
        for (String name : java.util.List.of("One", "Two", "Three")) {
            Number label = owner.as().body(Map.of("name", name, "color", "BLUE")).post("/api/orgs/" + owner.orgId() + "/labels")
                    .then().statusCode(201).extract().path("id");
            Api.createTask(owner, projectId, Map.of("title", name, "assigneeId", owner.userId(), "labelIds", java.util.List.of(label)));
        }
        assertThat(statements(owner, r -> r.get("/api/projects/" + projectId + "/tasks"))).isEqualTo(large);
        // Labels, with the number of tasks of each, in one query more than the labels.
        assertThat(statements(owner, r -> r.get("/api/orgs/" + owner.orgId() + "/labels"))).isLessThanOrEqualTo(4);
    }

    @Test
    void peopleAreLookedUpTogether() {
        // Thirty-six weeks in the queue, five members, five organisations, a comment that mentions somebody.
        // The comment also reads how the people it notifies want to hear of it, in one query for all.
        assertThat(statements(org.owner(), r -> r.get(orgPath("/timesheets")))).isLessThanOrEqualTo(9);
        assertThat(statements(org.owner(), r -> r.get(orgPath("/members")))).isLessThanOrEqualTo(4);
        assertThat(statements(org.owner(), r -> r.get("/api/me"))).isLessThanOrEqualTo(4);
        assertThat(statements(org.owner(), r -> r.body(Map.of("body", "Over to @" + org.manager().handle()))
                .post("/api/tasks/" + org.bigProjectTaskId() + "/comments"))).isLessThanOrEqualTo(12);
    }

    @Test
    void theChatChannelsAreAskedForOnceWhateverTheirNumber() {
        Account owner = Api.signup("Chat Owner");
        long projectId = Api.createProject(owner, "CHATQ");
        String path = "/api/orgs/" + owner.orgId() + "/chat-channels";
        java.util.function.LongSupplier finishing = () -> {
            long task = Api.createTask(owner, projectId, Map.of("title", "Step"));
            Statistics statistics = sessionFactory.getStatistics();
            statistics.clear();
            owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + task).then().statusCode(200);
            return statistics.getPrepareStatementCount();
        };
        finishing.getAsLong();
        long none = finishing.getAsLong();
        for (int i = 0; i < 3; i++) {
            owner.as().body(Map.of("kind", "SLACK", "name", "#chat-" + i, "projectId", projectId,
                    "address", "https://hooks.slack.com/services/T0TEST/B0TEST/" + java.util.UUID.randomUUID().toString().replace("-", "")))
                    .post(path).then().statusCode(201);
        }
        // Only the line for each of them more, and the list is the channels and their projects.
        assertThat(finishing.getAsLong()).isEqualTo(none + 3);
        assertThat(statements(owner, r -> r.get(path))).isLessThanOrEqualTo(4);
    }

    @Test
    void theTasksOfAPersonDoNotGrowWithTheOrganisation() {
        // The session check, the membership, the organisation for its date, two hundred of the
        // thousand tasks and their projects.
        for (Account who : java.util.List.of(org.owner(), org.clientViewer())) {
            assertThat(statements(who, r -> r.queryParam("assigneeId", org.owner().userId()).queryParam("limit", 200)
                    .get(orgPath("/search")))).isLessThanOrEqualTo(5);
        }
    }

    @Test
    void approvingManyWeeksReadsAsMuchAsApprovingOne() {
        Account owner = Api.signup("Bulk Owner");
        long projectId = Api.createProject(owner, "BULKQ");
        java.time.LocalDate week = com.projectplanner.schedule.WorkCalendar.weekStart(
                java.time.LocalDate.now(java.time.ZoneOffset.UTC)).minusWeeks(1);
        String path = "/api/orgs/" + owner.orgId() + "/timesheets";
        for (int i = 0; i < 6; i++) {
            Account member = Api.signup("Bulk Member " + i);
            Api.addMember(owner, member, "MEMBER");
            member.as().body(Map.of("projectId", projectId, "date", week.toString(), "minutes", 60))
                    .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);
            member.as().body(Map.of("weekStart", week.toString())).post(path + "/submit").then().statusCode(200);
        }
        java.util.List<Map<String, Object>> queue = owner.as().get(path).then().statusCode(200).extract().jsonPath()
                .<Map<String, Object>>getList("$").stream()
                .map(s -> Map.<String, Object>of("id", s.get("id"), "submittedAt", s.get("submittedAt"))).toList();

        Statistics statistics = sessionFactory.getStatistics();
        statistics.clear();
        owner.as().body(Map.of("sheets", queue.subList(0, 1))).post(path + "/approve").then().statusCode(200);
        long one = statistics.getPrepareStatementCount();
        statistics.clear();
        owner.as().body(Map.of("sheets", queue.subList(1, 6))).post(path + "/approve").then().statusCode(200);
        long five = statistics.getPrepareStatementCount();

        // The session check, the membership, the weeks with their lock, the people and their
        // notification choices, and per week only what is written: its notification and its
        // line in the activity log (the updates go out as one batch).
        assertThat(one).isLessThanOrEqualTo(9);
        assertThat(five - one).isEqualTo(4 * 2);
    }

    @Test
    void changingManyTasksAtOnceSendsAsManyStatementsAsChangingAFew() {
        Account owner = Api.signup("Mass Owner");
        Account member = Api.signup("Mass Member");
        Api.addMember(owner, member, "MEMBER");
        long few = Api.createProject(owner, "FEW");
        long many = Api.createProject(owner, "MANY");
        java.util.List<Map<String, Object>> changes = java.util.List.of(Map.of("status", "IN_PROGRESS"),
                Map.of("assigneeId", member.userId()), Map.of("priority", "HIGH"), Map.of("phaseId", 0), Map.of("shiftDays", 5),
                Map.of("delete", true));
        long[] ofFew = bulkStatements(owner, few, 3, changes);
        long[] ofMany = bulkStatements(owner, many, 40, changes);

        // Hibernate sends the updates of all tasks as one prepared statement, in batches.
        assertThat(ofMany).isEqualTo(ofFew);
        // A move answers with two lists of tasks, the moved and the pushed ones, each with its checklists
        // in one query and its labels in another.
        for (long statements : ofMany) {
            assertThat(statements).isLessThanOrEqualTo(28);
        }
    }

    /**
     * What each change sends for {@code n} tasks with a subtask each, where every second one waits
     * for the one before it and one outside the selection waits for each of those.
     */
    private long[] bulkStatements(Account owner, long projectId, int n, java.util.List<Map<String, Object>> changes) {
        Number phaseId = owner.as().body(Map.of("name", "Phase")).post("/api/projects/" + projectId + "/phases").then().statusCode(201)
                .extract().path("id");
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            long first = Api.createTask(owner, projectId, Map.of("title", "First " + i, "startDate", "2026-03-02", "dueDate", "2026-03-03"));
            long second = Api.createTask(owner, projectId, Map.of("title", "Second " + i, "startDate", "2026-03-04", "dueDate", "2026-03-05"));
            long outside = Api.createTask(owner, projectId, Map.of("title", "Outside " + i, "startDate", "2026-03-06", "dueDate", "2026-03-06"));
            Api.createTask(owner, projectId, Map.of("title", "Part " + i, "parentId", first));
            owner.as().body(Map.of("predecessorId", first)).post("/api/tasks/" + second + "/dependencies").then().statusCode(201);
            owner.as().body(Map.of("predecessorId", second)).post("/api/tasks/" + outside + "/dependencies").then().statusCode(201);
            ids.add(first);
            ids.add(second);
        }
        Statistics statistics = sessionFactory.getStatistics();
        long[] counts = new long[changes.size()];
        for (int i = 0; i < counts.length; i++) {
            Map<String, Object> body = new java.util.HashMap<>(changes.get(i));
            body.put("taskIds", ids);
            body.computeIfPresent("phaseId", (key, value) -> phaseId);
            statistics.clear();
            owner.as().body(body).post("/api/projects/" + projectId + "/tasks/bulk").then().statusCode(200);
            counts[i] = statistics.getPrepareStatementCount();
        }
        return counts;
    }

    @Test
    void theLeadsOfTheListAreOneStatementForAllOfThem() {
        Account owner = Api.signup("Lee Lead");
        Account member = Api.signup("Lee Member");
        Api.addMember(owner, member, "MEMBER");
        long one = Api.createProject(owner, "LEAD-1");
        long two = Api.createProject(owner, "LEAD-2");
        String path = "/api/orgs/" + owner.orgId() + "/projects";
        long without = statements(owner, r -> r.get(path));
        for (long id : new long[] {one, two}) {
            owner.as().body(Map.of("name", "Led " + id, "code", "LEAD-" + (id == one ? 1 : 2), "status", "ACTIVE",
                    "leadId", id == one ? owner.userId() : member.userId())).put("/api/projects/" + id).then().statusCode(200);
        }
        assertThat(statements(owner, r -> r.get(path))).isEqualTo(without + 1);
    }

    @Test
    void writesOnTheBigProjectLookAtItsScheduleWithoutItsLinks() {
        // A time entry and a task edit on the project with a thousand tasks and twenty thousand
        // entries. After the write the schedule alerts read the project again under its lock,
        // its tasks, the holidays and its time, grouped: a fixed number, not one per task.
        String date = java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(2).toString();
        assertThat(statements(org.owner(), r -> r.body(Map.of("projectId", org.bigProjectId(), "date", date, "minutes", 15))
                .post(orgPath("/time-entries")))).isLessThanOrEqualTo(20);
        assertThat(statements(org.owner(), r -> r.body(Map.of("priority", "HIGH"))
                .patch("/api/tasks/" + org.bigProjectTaskId()))).isLessThanOrEqualTo(20);
    }

    @Test
    void aSmallOrganisationSendsAsManyAsALargeOne() {
        Account small = Api.signup("Sam Small");
        Api.createProject(small, "ONE");
        Api.createProject(small, "TWO", Api.createClient(small, "Small client"));
        String path = "/api/orgs/" + small.orgId();
        assertThat(statements(small, r -> r.get(path + "/projects")))
                .isEqualTo(statements(org.owner(), r -> r.get(orgPath("/projects"))));
    }
}
