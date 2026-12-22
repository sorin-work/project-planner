package com.projectplanner.task;

import com.projectplanner.activity.ActivityEntry;
import com.projectplanner.notification.Notification;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.project.PlanChanged;
import com.projectplanner.project.Phase;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.LockLog;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.projectplanner.support.Api.num;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class TaskImportResourceTest {

    /** Every plan that was reported as changed while the tests ran. */
    @Singleton
    public static class Changes {
        final List<Long> projects = new CopyOnWriteArrayList<>();

        void on(@Observes PlanChanged event) {
            projects.add(event.projectId());
        }

        long of(long projectId) {
            return projects.stream().filter(id -> id == projectId).count();
        }
    }

    @Inject
    Changes changes;

    @Inject
    SessionFactory sessionFactory;

    private static ValidatableResponse send(Account who, long projectId, boolean dryRun, Object... rows) {
        return who.as().body(Map.of("rows", List.of(rows), "dryRun", dryRun)).post("/api/projects/" + projectId + "/tasks/import").then();
    }

    private static List<Map<String, Object>> tasks(Account who, long projectId) {
        return who.as().get("/api/projects/" + projectId + "/tasks").then().statusCode(200).extract().jsonPath().getList("$");
    }

    private static Map<String, Object> named(List<Map<String, Object>> tasks, String title) {
        return tasks.stream().filter(t -> t.get("title").equals(title)).findFirst().orElseThrow();
    }

    private long activities(long projectId) {
        return QuarkusTransaction.requiringNew().call(() -> ActivityEntry.count("projectId", projectId));
    }

    private long notifications(long projectId) {
        return QuarkusTransaction.requiringNew().call(() -> Notification.count("projectId", projectId));
    }

    /** Only the ones an import sends. A plan with dates that are long past also sets off a schedule alert. */
    private long assignments(long projectId) {
        return QuarkusTransaction.requiringNew().call(() ->
                Notification.count("projectId = ?1 and type = ?2", projectId, NotificationType.ASSIGNED));
    }

    @Test
    void importsAPlanWithPhasesSubtasksPeopleAndMilestones() {
        Account owner = Api.signup("Ida Import");
        Account member = Api.signup("Mara Import");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "IMP-1");
        owner.as().body(Map.of("name", "Design")).post("/api/projects/" + projectId + "/phases").then().statusCode(201);
        long before = activities(projectId);

        send(owner, projectId, false,
                Map.of("title", "Buttons", "parent", "Screens", "assignee", "Mara Import", "status", "DONE"),
                Map.of("title", "Screens", "phase", "design", "description", " All of them ", "assignee", member.email(),
                        "priority", "HIGH", "estimateHours", 12.5, "startDate", "2026-03-02", "dueDate", "2026-03-06"),
                Map.of("title", "Launch", "phase", "Release", "dueDate", "2026-03-20", "milestone", true, "assignee", owner.email()))
                .statusCode(200)
                .body("imported", equalTo(true))
                .body("newPhases", contains("Release"))
                .body("rows.row", contains(1, 2, 3))
                .body("rows.taskId", everyItem(notNullValue()))
                .body("rows.phase", contains("Design", "Design", "Release"))
                .body("rows.mistakes", everyItem(empty()));

        List<Map<String, Object>> made = tasks(owner, projectId);
        assertThat(made).hasSize(3);
        Map<String, Object> screens = named(made, "Screens");
        assertThat(screens).containsEntry("description", "All of them").containsEntry("priority", "HIGH").containsEntry("status", "TODO")
                .containsEntry("startDate", "2026-03-02").containsEntry("dueDate", "2026-03-06").containsEntry("assigneeName", "Mara Import")
                .containsEntry("subtaskCount", 1);
        assertThat(((Number) screens.get("estimateHours")).doubleValue()).isEqualTo(12.5);
        assertThat(named(made, "Buttons")).containsEntry("parentId", screens.get("id")).containsEntry("phaseId", screens.get("phaseId"))
                .containsKey("completedAt");
        assertThat(named(made, "Launch")).containsEntry("startDate", "2026-03-20").containsEntry("milestone", true).doesNotContainKey("completedAt");
        owner.as().get("/api/projects/" + projectId + "/phases").then().body("name", contains("Design", "Release"))
                .body("position", contains(0, 1));

        // One entry for the file, one notification for the two tasks, one event. The owner's own task tells nobody.
        assertThat(activities(projectId) - before).isEqualTo(1);
        owner.as().get("/api/projects/" + projectId + "/activity").then().statusCode(200)
                .body("[0].action", equalTo("task.imported"))
                .body("[0].summary", equalTo("Imported 3 tasks from a CSV file, with 1 new phase"));
        member.as().get("/api/notifications").then().statusCode(200)
                .body("findAll { it.projectId == " + projectId + " }.message", contains("Ida Import assigned you 2 tasks in Project IMP-1"))
                .body("find { it.projectId == " + projectId + " }.taskId", nullValue());
        assertThat(assignments(projectId)).isEqualTo(1);
        assertThat(changes.of(projectId)).isEqualTo(1);
    }

    @Test
    void oneTaskForAPersonIsNamedInTheirNotification() {
        Account owner = Api.signup("Otto Import");
        Account member = Api.signup("Mio Import");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "IMP-2");

        int taskId = send(owner, projectId, false, Map.of("title", "Only one", "assignee", member.email())).statusCode(200)
                .extract().path("rows[0].taskId");

        member.as().get("/api/notifications").then()
                .body("find { it.projectId == " + projectId + " }.message", equalTo("Otto Import assigned you Only one in Project IMP-2"))
                .body("find { it.projectId == " + projectId + " }.taskId", equalTo(taskId));
    }

    @Test
    void aDryRunSaysTheSameAndWritesNothing() {
        Account owner = Api.signup("Dora Import");
        Account member = Api.signup("Dan Import");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "IMP-3");
        long before = activities(projectId);
        Object[] rows = {Map.of("title", "One", "phase", "New", "assignee", member.email()), Map.of("title", "Two", "parent", "One")};

        LockLog.start();
        send(owner, projectId, true, rows).statusCode(200)
                .body("imported", equalTo(false))
                .body("newPhases", contains("New"))
                .body("rows.taskId", everyItem(nullValue()))
                .body("rows.phase", contains("New", "New"))
                .body("rows.mistakes", everyItem(empty()));
        assertThat(LockLog.stop()).as("nothing is locked either").isEmpty();

        assertThat(tasks(owner, projectId)).isEmpty();
        owner.as().get("/api/projects/" + projectId + "/phases").then().body("$", hasSize(0));
        assertThat(activities(projectId)).isEqualTo(before);
        assertThat(notifications(projectId)).isZero();
        assertThat(changes.of(projectId)).isZero();

        // And what a dry run found nothing wrong with is imported.
        send(owner, projectId, false, rows).statusCode(200).body("imported", equalTo(true));
        assertThat(tasks(owner, projectId)).hasSize(2);
    }

    @Test
    void oneMistakeInTheFileImportsNothing() {
        Account owner = Api.signup("Mina Import");
        long projectId = Api.createProject(owner, "IMP-4");
        long before = activities(projectId);

        send(owner, projectId, false,
                Map.of("title", "Fine", "phase", "New"),
                Map.of("title", "Not fine", "assignee", "nobody@example.com", "startDate", "2026-03-05", "dueDate", "2026-03-04"))
                .statusCode(200)
                .body("imported", equalTo(false))
                .body("rows[0].mistakes", empty())
                .body("rows[1].mistakes.field", contains("assignee", "dueDate"))
                .body("rows[1].mistakes.code", contains("unknown_assignee", "invalid_dates"))
                .body("rows[1].mistakes[0].message", equalTo("Nobody on the team has the name or the email address \"nobody@example.com\""));

        assertThat(tasks(owner, projectId)).isEmpty();
        owner.as().get("/api/projects/" + projectId + "/phases").then().body("$", hasSize(0));
        assertThat(activities(projectId)).isEqualTo(before);
        assertThat(changes.of(projectId)).isZero();

        owner.as().body(Map.of("rows", List.of(Map.of("title", "Not fine", "assignee", "nobody@example.com")), "leaveUnknownUnassigned", true))
                .post("/api/projects/" + projectId + "/tasks/import").then().statusCode(200)
                .body("imported", equalTo(true)).body("rows[0].assigneeId", nullValue());
    }

    @Test
    void onlyTheTeamImportsAndOnlyManagersMakePhases() {
        Account owner = Api.signup("Rita Import");
        Account member = Api.signup("Max Import");
        Account viewer = Api.signup("Vera Import");
        Account stranger = Api.signup("Stan Import");
        long clientId = Api.createClient(owner, "Client");
        long projectId = Api.createProject(owner, "IMP-5", clientId);
        Api.addMember(owner, member, "MEMBER");
        Api.addMember(owner, viewer, "CLIENT", clientId);

        for (boolean dryRun : new boolean[]{true, false}) {
            send(viewer, projectId, dryRun, Map.of("title", "x")).statusCode(403).body("code", equalTo("forbidden"));
            send(stranger, projectId, dryRun, Map.of("title", "x")).statusCode(404);
            // Adding a phase is for owners and managers, by hand and by file.
            send(member, projectId, dryRun, Map.of("title", "x", "phase", "New")).statusCode(200)
                    .body("imported", equalTo(false)).body("rows[0].mistakes.code", contains("unknown_phase"));
        }
        // A client viewer can't be given a task, whatever the file says.
        send(member, projectId, false, Map.of("title", "x", "assignee", viewer.email())).statusCode(200)
                .body("rows[0].mistakes.code", contains("unknown_assignee"));
        assertThat(tasks(owner, projectId)).isEmpty();

        send(member, projectId, false, Map.of("title", "x")).statusCode(200).body("imported", equalTo(true));
    }

    @Test
    void importedTasksGoBehindTheOnesInTheirColumn() {
        Account owner = Api.signup("Pia Import");
        long projectId = Api.createProject(owner, "IMP-6");
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        long b = Api.createTask(owner, projectId, Map.of("title", "B"));
        Api.createTask(owner, projectId, Map.of("title", "C"));
        Api.createTask(owner, projectId, Map.of("title", "D"));
        Api.createTask(owner, projectId, Map.of("title", "C1", "parentId", b));
        // Leaves the places 2 and 3 for two tasks: counting them would put the next one in front of D.
        owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + a).then().statusCode(200);
        owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + b).then().statusCode(200);

        send(owner, projectId, false, Map.of("title", "E"), Map.of("title", "E1", "parent", "E", "status", "DONE"),
                Map.of("title", "E2", "parent", "E"), Map.of("title", "F", "status", "DONE"), Map.of("title", "G")).statusCode(200);
        Api.createTask(owner, projectId, Map.of("title", "H"));

        List<Map<String, Object>> all = tasks(owner, projectId);
        assertThat(all.stream().filter(t -> !t.containsKey("parentId") && t.get("status").equals("TODO")).map(t -> t.get("title")))
                .containsExactly("C", "D", "E", "G", "H");
        assertThat(all.stream().filter(t -> !t.containsKey("parentId") && t.get("status").equals("DONE")).map(t -> t.get("title")))
                .containsExactly("A", "B", "F");
        assertThat(all.stream().filter(t -> t.containsKey("parentId")).map(t -> t.get("title"))).containsExactly("C1", "E1", "E2");
    }

    @Test
    void theSizeOfAFileAndOfAProjectIsLimited() {
        Account owner = Api.signup("Lola Import");
        long projectId = Api.createProject(owner, "IMP-7");
        send(owner, projectId, true).statusCode(400).body("code", equalTo("validation_failed"));
        send(owner, projectId, true, rows(1001, "x")).statusCode(400).body("code", equalTo("validation_failed"));
        owner.as().body("{\"rows\": [null]}").post("/api/projects/" + projectId + "/tasks/import").then().statusCode(400);
        owner.as().body("{\"rows\": [{\"title\": \"x\", \"startDate\": \"03/04/2026\"}]}")
                .post("/api/projects/" + projectId + "/tasks/import").then().statusCode(400);

        int limit = TaskImporter.maxProjectTasks;
        TaskImporter.maxProjectTasks = 3;
        try {
            send(owner, projectId, false, rows(2, "x")).statusCode(200);
            send(owner, projectId, true, rows(2, "y")).statusCode(409).body("code", equalTo("too_many_tasks"));
            send(owner, projectId, false, rows(1, "y")).statusCode(200);
        } finally {
            TaskImporter.maxProjectTasks = limit;
        }
    }

    private static Object[] rows(int count, String title) {
        List<Object> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(Map.of("title", title + i));
        }
        return rows.toArray();
    }

    /** A plan of {@code groups} times ten rows: a phase, a parent and eight subtasks each, and one more task for the second person. */
    private static Object[] plan(int groups, Account first, Account second) {
        // Not overdue whenever this runs: a project that goes off track sends a few statements more.
        LocalDate due = LocalDate.now(ZoneOffset.UTC).plusDays(30);
        List<Object> rows = new ArrayList<>();
        for (int g = 0; g < groups; g++) {
            for (int i = 0; i < 8; i++) {
                rows.add(Map.of("title", "Step " + i, "parent", "Group " + g, "assignee", first.email(), "dueDate", due.plusDays(i).toString()));
            }
            rows.add(Map.of("title", "Group " + g, "phase", "Phase " + g, "estimateHours", 4));
            rows.add(Map.of("title", "Extra " + g, "assignee", second.email(), "status", "IN_PROGRESS"));
        }
        return rows.toArray();
    }

    @Test
    void aThousandRowsSendAsManyStatementsAsTen() {
        Account owner = Api.signup("Quinn Import");
        Account first = Api.signup("Fay Import");
        Account second = Api.signup("Sol Import");
        Api.addMember(owner, first, "MEMBER");
        Api.addMember(owner, second, "MEMBER");
        long small = Api.createProject(owner, "IMP-8");
        long large = Api.createProject(owner, "IMP-9");
        Api.createProject(owner, "IMP-10");

        // The tasks and the phases go in batches past Hibernate and are not in the count. Everything
        // else is: a read for each row, or an entity saved for each, would show here at once.
        long ten = statements(() -> send(owner, small, false, plan(1, first, second)).statusCode(200).body("imported", equalTo(true)));
        long thousand = statements(() -> send(owner, large, false, plan(100, first, second)).statusCode(200).body("imported", equalTo(true)));
        long dry = statements(() -> send(owner, large, true, plan(1, first, second)).statusCode(200));

        assertThat(thousand).isEqualTo(ten);
        // The session check, the project, the membership (read twice), the lock, what the project has (three), the places
        // (three), the entry, the person who imports, the choices of the others and two notifications. The other
        // five are the schedule alerts, which look at the project after every change of its plan.
        assertThat(thousand).isLessThanOrEqualTo(21);
        // The session check, the project, the membership (twice) and what the project has.
        assertThat(dry).isLessThanOrEqualTo(7);

        assertThat(assignments(large)).isEqualTo(2);
        List<Map<String, Object>> made = tasks(owner, large);
        assertThat(made).hasSize(1000);
        Object lastGroup = named(made, "Group 99").get("id");
        assertThat(made.stream().filter(t -> lastGroup.equals(t.get("parentId"))).map(t -> t.get("title")))
                .containsExactly("Step 0", "Step 1", "Step 2", "Step 3", "Step 4", "Step 5", "Step 6", "Step 7");
        assertThat(QuarkusTransaction.requiringNew().call(() -> Phase.count("projectId", large))).isEqualTo(100);
        owner.as().get("/api/projects/" + large + "/tasks").then()
                .body("find { it.title == 'Group 7' }.estimateHours", num(4));
    }

    private long statements(Runnable request) {
        Statistics statistics = sessionFactory.getStatistics();
        statistics.clear();
        request.run();
        return statistics.getPrepareStatementCount();
    }

    @Test
    void theProjectIsLockedOnceBeforeAnythingIsWritten() {
        Account owner = Api.signup("Lou Import");
        long projectId = Api.createProject(owner, "IMP-11");

        LockLog.start();
        send(owner, projectId, false, Map.of("title", "x")).statusCode(200);
        assertThat(LockLog.stop()).containsExactly("projects");
    }
}
