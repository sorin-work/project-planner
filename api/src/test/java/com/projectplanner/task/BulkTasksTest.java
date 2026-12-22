package com.projectplanner.task;

import com.projectplanner.attachment.Attachment;
import com.projectplanner.attachment.AttachmentStore;
import com.projectplanner.project.PlanChanged;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.LockLog;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.response.ValidatableResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.LongStream;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class BulkTasksTest {

    // 2026-03-02 is a Monday.

    @Inject
    AttachmentStore store;

    @Inject
    PlanChanges planChanges;

    /** Every {@link PlanChanged} of the run, by project. */
    @ApplicationScoped
    static class PlanChanges {
        final List<Long> projects = new CopyOnWriteArrayList<>();

        void on(@Observes PlanChanged event) {
            projects.add(event.projectId());
        }

        long of(long projectId) {
            return projects.stream().filter(id -> id == projectId).count();
        }
    }

    private static ValidatableResponse bulk(Account who, long projectId, List<Long> ids, Map<String, Object> change) {
        Map<String, Object> body = new HashMap<>(change);
        body.put("taskIds", ids);
        return who.as().body(body).post("/api/projects/" + projectId + "/tasks/bulk").then();
    }

    private static long task(Account who, long projectId, String title, String start, String due) {
        return Api.createTask(who, projectId, Map.of("title", title, "startDate", start, "dueDate", due));
    }

    private static void link(Account who, long predecessor, long successor) {
        who.as().body(Map.of("predecessorId", predecessor)).post("/api/tasks/" + successor + "/dependencies").then().statusCode(201);
    }

    private static JsonPath tasks(Account who, long projectId) {
        return who.as().get("/api/projects/" + projectId + "/tasks").then().statusCode(200).extract().jsonPath();
    }

    private static String dates(Account who, long taskId) {
        JsonPath t = who.as().get("/api/tasks/" + taskId).then().statusCode(200).extract().jsonPath();
        return t.getString("startDate") + " " + t.getString("dueDate");
    }

    /** The lines of the project's activity with this action, newest first. */
    private static List<String> activity(Account who, long projectId, String action) {
        return who.as().get("/api/projects/" + projectId + "/activity").then().statusCode(200).extract().jsonPath()
                .getList("findAll { it.action == '" + action + "' }.summary");
    }

    private static List<String> column(JsonPath tasks, String status) {
        return tasks.getList("findAll { it.status == '" + status + "' && it.parentId == null }.sort { it.position }.title");
    }

    private static List<Integer> places(JsonPath tasks, String status) {
        return tasks.getList("findAll { it.status == '" + status + "' && it.parentId == null }.position.sort()");
    }

    @Test
    void aStatusPutsTheCardsAtTheEndOfTheColumnInTheirOrder() {
        Account owner = Api.signup("Ada");
        long projectId = Api.createProject(owner, "BSTAT");
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        long b = Api.createTask(owner, projectId, Map.of("title", "B"));
        long c = Api.createTask(owner, projectId, Map.of("title", "C"));
        long d = Api.createTask(owner, projectId, Map.of("title", "D", "status", "IN_PROGRESS"));
        long done = Api.createTask(owner, projectId, Map.of("title", "Done before", "status", "DONE"));
        long sub = Api.createTask(owner, projectId, Map.of("title", "Part of B", "parentId", b));
        String completed = owner.as().get("/api/tasks/" + done).then().extract().path("completedAt");
        long before = planChanges.of(projectId);

        bulk(owner, projectId, List.of(d, c, a, sub, done, a), Map.of("status", "DONE")).statusCode(200)
                // The one that was done already is not a change, and an id that is sent twice counts once.
                .body("changed.id", containsInAnyOrder((int) a, (int) c, (int) d, (int) sub))
                .body("changed.findAll { it.completedAt == null }", empty())
                .body("rescheduled", empty()).body("deleted", empty()).body("withoutDates", empty());

        JsonPath tasks = tasks(owner, projectId);
        assertThat(column(tasks, "DONE")).containsExactly("Done before", "A", "C", "D");
        assertThat(places(tasks, "DONE")).containsExactly(0, 1, 2, 3);
        assertThat(column(tasks, "TODO")).containsExactly("B");
        assertThat(places(tasks, "TODO")).containsExactly(0);
        assertThat(tasks.getString("find { it.id == " + done + " }.completedAt")).isEqualTo(completed);
        assertThat(planChanges.of(projectId) - before).isEqualTo(1);
        assertThat(activity(owner, projectId, "task.status")).containsExactly("Moved 4 tasks to done");

        // A card that is made now goes to the end of the column that was left.
        Api.createTask(owner, projectId, Map.of("title", "New"));
        assertThat(column(tasks(owner, projectId), "TODO")).containsExactly("B", "New");

        bulk(owner, projectId, List.of(a), Map.of("status", "TODO")).statusCode(200).body("changed[0].completedAt", nullValue());
        assertThat(activity(owner, projectId, "task.status")).containsExactly("Moved A to todo", "Moved 4 tasks to done");
        assertThat(places(tasks(owner, projectId), "DONE")).containsExactly(0, 1, 2);
    }

    @Test
    void whatIsLikeThatAlreadyChangesNothingAndSaysNothing() {
        Account owner = Api.signup("Bo");
        long projectId = Api.createProject(owner, "BSAME");
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        String updated = owner.as().get("/api/tasks/" + a).then().extract().path("updatedAt");
        int lines = owner.as().get("/api/projects/" + projectId + "/activity").then().extract().jsonPath().getList("$").size();
        long before = planChanges.of(projectId);

        for (Map<String, Object> change : List.<Map<String, Object>>of(Map.of("status", "TODO"), Map.of("priority", "MEDIUM"),
                Map.of("clearAssignee", true), Map.of("clearPhase", true), Map.of("shiftDays", 0))) {
            bulk(owner, projectId, List.of(a), change).statusCode(200).body("changed", empty());
        }
        owner.as().get("/api/tasks/" + a).then().body("updatedAt", equalTo(updated));
        owner.as().get("/api/projects/" + projectId + "/activity").then().body("$", hasSize(lines));
        assertThat(planChanges.of(projectId)).isEqualTo(before);
    }

    @Test
    void manyTasksForOnePersonAreOneNotification() {
        Account owner = Api.signup("Cleo");
        Account member = Api.signup("Dov");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "BASSIGN");
        List<Long> ids = LongStream.range(0, 20).map(i -> Api.createTask(owner, projectId, Map.of("title", "Task " + i))).boxed().toList();
        bulk(owner, projectId, ids, Map.of("assigneeId", member.userId())).statusCode(200)
                .body("changed", hasSize(20)).body("changed[0].assigneeName", equalTo("Dov"));

        member.as().get("/api/notifications").then()
                .body("findAll { it.type == 'ASSIGNED' }", hasSize(1))
                .body("[0].message", equalTo("Cleo assigned you 20 tasks in Project BASSIGN"))
                .body("[0].projectId", equalTo((int) projectId))
                .body("[0].taskId", nullValue());
        assertThat(activity(owner, projectId, "task.assigned")).containsExactly("Assigned 20 tasks to Dov");

        // One more task among those Dov has already is one task, by its name and with a link to it.
        long another = Api.createTask(owner, projectId, Map.of("title", "One more"));
        List<Long> withAnother = new ArrayList<>(ids);
        withAnother.add(another);
        bulk(owner, projectId, withAnother, Map.of("assigneeId", member.userId())).statusCode(200).body("changed", hasSize(1));
        member.as().get("/api/notifications").then()
                .body("findAll { it.type == 'ASSIGNED' }", hasSize(2))
                .body("[0].message", equalTo("Cleo assigned you One more in Project BASSIGN"))
                .body("[0].taskId", equalTo((int) another));

        // Nobody hears of what they do themselves, or of tasks that are taken away.
        bulk(owner, projectId, ids, Map.of("assigneeId", owner.userId())).statusCode(200);
        owner.as().get("/api/notifications").then().body("findAll { it.type == 'ASSIGNED' }", empty());
        bulk(owner, projectId, ids, Map.of("clearAssignee", true)).statusCode(200).body("changed", hasSize(20))
                .body("changed[0].assigneeId", nullValue());
        member.as().get("/api/notifications").then().body("findAll { it.type == 'ASSIGNED' }", hasSize(2));
        assertThat(activity(owner, projectId, "task.unassigned")).containsExactly("Left 20 tasks with nobody assigned");
    }

    @Test
    void priorityAndPhase() {
        Account owner = Api.signup("Eve");
        long projectId = Api.createProject(owner, "BPHASE");
        Number phase = owner.as().body(Map.of("name", "Launch")).post("/api/projects/" + projectId + "/phases").then().statusCode(201)
                .extract().path("id");
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        long b = Api.createTask(owner, projectId, Map.of("title", "B", "priority", "URGENT"));

        bulk(owner, projectId, List.of(a, b), Map.of("priority", "URGENT")).statusCode(200).body("changed.id", contains((int) a));
        bulk(owner, projectId, List.of(a, b), Map.of("phaseId", phase)).statusCode(200).body("changed.phaseId", contains(phase, phase));
        assertThat(activity(owner, projectId, "task.priority")).containsExactly("Set the priority of A to urgent");
        bulk(owner, projectId, List.of(a, b), Map.of("clearPhase", true)).statusCode(200)
                .body("changed.phaseId", contains(nullValue(), nullValue()));
        assertThat(activity(owner, projectId, "task.phase"))
                .containsExactly("Moved 2 tasks out of their phase", "Moved 2 tasks to the phase Launch");
    }

    @Test
    void aChainMovesTogetherAndWhatWaitsForItIsPushedOnce() {
        Account owner = Api.signup("Finn");
        long projectId = Api.createProject(owner, "BCHAIN");
        long a = task(owner, projectId, "A", "2026-03-02", "2026-03-03");
        long b = task(owner, projectId, "B", "2026-03-04", "2026-03-05");
        long c = task(owner, projectId, "C", "2026-03-06", "2026-03-06");
        long after = task(owner, projectId, "After", "2026-03-09", "2026-03-10");
        long someday = Api.createTask(owner, projectId, Map.of("title", "Someday"));
        long launch = Api.createTask(owner, projectId, Map.of("title", "Launch", "milestone", true, "dueDate", "2026-03-06"));
        long dueOnly = Api.createTask(owner, projectId, Map.of("title", "Due", "dueDate", "2026-03-06"));
        link(owner, a, b);
        link(owner, b, c);
        link(owner, c, after);
        long before = planChanges.of(projectId);

        bulk(owner, projectId, List.of(c, a, b, someday, launch, dueOnly), Map.of("shiftDays", 5)).statusCode(200)
                .body("changed.id", containsInAnyOrder((int) a, (int) b, (int) c, (int) launch, (int) dueOnly))
                .body("rescheduled.id", contains((int) after))
                .body("withoutDates.id", contains((int) someday))
                .body("withoutDates.title", contains("Someday"));

        assertThat(dates(owner, a)).isEqualTo("2026-03-09 2026-03-10");
        assertThat(dates(owner, b)).isEqualTo("2026-03-11 2026-03-12");
        assertThat(dates(owner, c)).isEqualTo("2026-03-13 2026-03-13");
        assertThat(dates(owner, after)).isEqualTo("2026-03-16 2026-03-17");
        assertThat(dates(owner, launch)).isEqualTo("2026-03-13 2026-03-13");
        assertThat(dates(owner, dueOnly)).isEqualTo("null 2026-03-13");
        assertThat(planChanges.of(projectId) - before).isEqualTo(1);
        assertThat(activity(owner, projectId, "task.rescheduled")).containsExactly("Moved 5 tasks 5 working days later");
        assertThat(activity(owner, projectId, "task.cascade")).hasSize(1);

        // Only tasks without dates: nothing moves, and the answer says which.
        bulk(owner, projectId, List.of(someday), Map.of("shiftDays", 5)).statusCode(200)
                .body("changed", empty()).body("withoutDates", hasSize(1));
    }

    @Test
    void theChosenTasksKeepTheirPlacesInAPartOfAChainAndEarlier() {
        Account owner = Api.signup("Gil");
        long projectId = Api.createProject(owner, "BPART");
        long a = task(owner, projectId, "A", "2026-03-02", "2026-03-03");
        long between = task(owner, projectId, "Between", "2026-03-04", "2026-03-05");
        long c = task(owner, projectId, "C", "2026-03-06", "2026-03-06");
        link(owner, a, between);
        link(owner, between, c);

        // Later: the one between is pushed just behind A, and C has moved its five days and no more.
        bulk(owner, projectId, List.of(a, c), Map.of("shiftDays", 5)).statusCode(200).body("rescheduled.id", contains((int) between));
        assertThat(dates(owner, a)).isEqualTo("2026-03-09 2026-03-10");
        assertThat(dates(owner, between)).isEqualTo("2026-03-11 2026-03-12");
        assertThat(dates(owner, c)).isEqualTo("2026-03-13 2026-03-13");
        owner.as().get("/api/projects/" + projectId + "/schedule-issues").then().body("$", empty());

        // Earlier: nothing is pulled along, and C stays where it was put, which the plan reports.
        bulk(owner, projectId, List.of(a, c), Map.of("shiftDays", -5)).statusCode(200).body("rescheduled", empty());
        assertThat(dates(owner, a)).isEqualTo("2026-03-02 2026-03-03");
        assertThat(dates(owner, between)).isEqualTo("2026-03-11 2026-03-12");
        assertThat(dates(owner, c)).isEqualTo("2026-03-06 2026-03-06");
        owner.as().get("/api/projects/" + projectId + "/schedule-issues").then().body("taskId", contains((int) c));
        assertThat(activity(owner, projectId, "task.rescheduled"))
                .containsExactly("Moved 2 tasks 5 working days earlier", "Moved 2 tasks 5 working days later");
    }

    @Test
    void aParentAndItsSubtaskMoveOnceEachAndHolidaysCount() {
        Account owner = Api.signup("Hana");
        owner.as().body(Map.of("date", "2026-03-05", "name", "Holiday")).post("/api/orgs/" + owner.orgId() + "/holidays")
                .then().statusCode(201);
        long projectId = Api.createProject(owner, "BPARENT");
        long parent = task(owner, projectId, "Parent", "2026-03-02", "2026-03-04");
        long child = Api.createTask(owner, projectId, Map.of("title", "Child", "parentId", parent,
                "startDate", "2026-03-04", "dueDate", "2026-03-04"));
        long other = Api.createTask(owner, projectId, Map.of("title", "Other child", "parentId", parent,
                "startDate", "2026-03-02", "dueDate", "2026-03-02"));

        bulk(owner, projectId, List.of(parent, child), Map.of("shiftDays", 1)).statusCode(200)
                .body("changed.id", containsInAnyOrder((int) parent, (int) child)).body("rescheduled", empty());
        // Tuesday to Friday is three working days around the holiday, and Wednesday goes on to Friday.
        assertThat(dates(owner, parent)).isEqualTo("2026-03-03 2026-03-06");
        assertThat(dates(owner, child)).isEqualTo("2026-03-06 2026-03-06");
        // A subtask that was not chosen stays, as when the parent is moved alone.
        assertThat(dates(owner, other)).isEqualTo("2026-03-02 2026-03-02");
    }

    @Test
    void deletingTakesSubtasksLinksAndFilesAlong() {
        Account owner = Api.signup("Ivo");
        long projectId = Api.createProject(owner, "BDEL");
        long parent = Api.createTask(owner, projectId, Map.of("title", "Parent"));
        long child = Api.createTask(owner, projectId, Map.of("title", "Child", "parentId", parent));
        long hidden = Api.createTask(owner, projectId, Map.of("title", "Not chosen", "parentId", parent));
        long other = Api.createTask(owner, projectId, Map.of("title", "Other"));
        long stays = Api.createTask(owner, projectId, Map.of("title", "Stays"));
        long loose = Api.createTask(owner, projectId, Map.of("title", "Loose part", "parentId", stays));
        link(owner, hidden, stays);
        link(owner, stays, other);
        String gone = file(owner, hidden);
        String kept = file(owner, stays);
        owner.as().body(Map.of("projectId", projectId, "taskId", other, "date", "2026-03-02", "minutes", 60))
                .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);
        long before = planChanges.of(projectId);

        bulk(owner, projectId, List.of(child, parent, other, loose), Map.of("delete", true)).statusCode(200)
                .body("deleted", containsInAnyOrder((int) parent, (int) child, (int) hidden, (int) other, (int) loose))
                .body("changed", empty());

        assertThat(tasks(owner, projectId).getList("title")).containsExactly("Stays");
        owner.as().get("/api/projects/" + projectId + "/dependencies").then().body("$", empty());
        assertThat(store.exists(gone)).isFalse();
        assertThat(store.exists(kept)).isTrue();
        assertThat(planChanges.of(projectId) - before).isEqualTo(1);
        List<String> lines = activity(owner, projectId, "task.deleted");
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).startsWith("Deleted 2 tasks and 3 subtasks: ").contains("Parent", "Child", "Other", "Loose part");
        // The time that was logged stays, on the project.
        owner.as().get("/api/orgs/" + owner.orgId() + "/time-entries?from=2026-03-02&to=2026-03-02").then().statusCode(200)
                .body("$", hasSize(1)).body("[0].taskId", nullValue());
    }

    private String file(Account who, long taskId) {
        Number id = given().auth().oauth2(who.token())
                .multiPart("file", "notes.txt", "Notes".getBytes(StandardCharsets.UTF_8), "text/plain")
                .post("/api/tasks/" + taskId + "/attachments").then().statusCode(201).extract().path("id");
        return QuarkusTransaction.requiringNew().call(() -> Attachment.<Attachment>findById(id.longValue()).storageKey);
    }

    @Test
    void oneTaskThatIsNotInTheProjectRefusesAllOfThem() {
        Account owner = Api.signup("Jo");
        long projectId = Api.createProject(owner, "BALL");
        long elsewhere = Api.createProject(owner, "BELSE");
        long a = task(owner, projectId, "A", "2026-03-02", "2026-03-03");
        long foreign = task(owner, elsewhere, "Foreign", "2026-03-02", "2026-03-03");
        for (Map<String, Object> change : List.<Map<String, Object>>of(Map.of("status", "DONE"), Map.of("shiftDays", 5),
                Map.of("delete", true), Map.of("assigneeId", owner.userId()))) {
            for (long wrong : new long[] {foreign, 999_999_999L}) {
                bulk(owner, projectId, List.of(a, wrong), change).statusCode(400).body("code", equalTo("unknown_task"));
            }
        }
        for (long id : new long[] {a, foreign}) {
            owner.as().get("/api/tasks/" + id).then().statusCode(200).body("status", equalTo("TODO"))
                    .body("startDate", equalTo("2026-03-02")).body("assigneeId", nullValue());
        }
    }

    @Test
    void takesExactlyOneChangeAndUpToTwoHundredTasks() {
        Account owner = Api.signup("Kit");
        long projectId = Api.createProject(owner, "BONE");
        long elsewhere = Api.createProject(owner, "BONE2");
        Number foreignPhase = owner.as().body(Map.of("name", "Elsewhere")).post("/api/projects/" + elsewhere + "/phases").then()
                .statusCode(201).extract().path("id");
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        Account stranger = Api.signup("Lou");

        bulk(owner, projectId, List.of(a), Map.of()).statusCode(400).body("code", equalTo("one_change"));
        bulk(owner, projectId, List.of(a), Map.of("delete", false)).statusCode(400).body("code", equalTo("one_change"));
        bulk(owner, projectId, List.of(a), Map.of("status", "DONE", "priority", "LOW")).statusCode(400).body("code", equalTo("one_change"));
        bulk(owner, projectId, List.of(a), Map.of("assigneeId", owner.userId(), "clearAssignee", true)).statusCode(400)
                .body("code", equalTo("one_change"));
        bulk(owner, projectId, List.of(a), Map.of("phaseId", foreignPhase)).statusCode(400).body("code", equalTo("unknown_phase"));
        bulk(owner, projectId, List.of(a), Map.of("assigneeId", stranger.userId())).statusCode(400).body("code", equalTo("unknown_assignee"));

        bulk(owner, projectId, List.of(), Map.of("status", "DONE")).statusCode(400).body("code", equalTo("validation_failed"));
        bulk(owner, projectId, LongStream.rangeClosed(1, 201).boxed().toList(), Map.of("status", "DONE")).statusCode(400)
                .body("code", equalTo("validation_failed"));
        bulk(owner, projectId, List.of(a), Map.of("shiftDays", 4000)).statusCode(400).body("code", equalTo("validation_failed"));
        owner.as().get("/api/tasks/" + a).then().body("status", equalTo("TODO"));
    }

    @Test
    void isForTheTeam() {
        Account owner = Api.signup("Mia");
        long clientId = Api.createClient(owner, "Client");
        long projectId = Api.createProject(owner, "BTEAM", clientId);
        long a = Api.createTask(owner, projectId, Map.of("title", "A"));
        Account member = Api.signup("Noa");
        Api.addMember(owner, member, "MEMBER");
        Account viewer = Api.signup("Ola");
        Api.addMember(owner, viewer, "CLIENT", clientId);
        Account stranger = Api.signup("Pat");

        bulk(viewer, projectId, List.of(a), Map.of("delete", true)).statusCode(403);
        bulk(stranger, projectId, List.of(a), Map.of("delete", true)).statusCode(404);
        given().contentType("application/json").body(Map.of("taskIds", List.of(a), "delete", true))
                .post("/api/projects/" + projectId + "/tasks/bulk").then().statusCode(401);
        owner.as().get("/api/tasks/" + a).then().statusCode(200);
        bulk(member, projectId, List.of(a), Map.of("priority", "LOW")).statusCode(200).body("changed", hasSize(1));
    }

    @Test
    void takesTheProjectsRow() {
        Account owner = Api.signup("Ros");
        Account member = Api.signup("Sid");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "BLOCK");
        long a = task(owner, projectId, "A", "2026-03-02", "2026-03-03");
        long b = task(owner, projectId, "B", "2026-03-02", "2026-03-03");
        for (Map<String, Object> change : List.<Map<String, Object>>of(Map.of("status", "DONE"), Map.of("assigneeId", member.userId()),
                Map.of("shiftDays", 1), Map.of("delete", true))) {
            LockLog.start();
            bulk(owner, projectId, List.of(a, b), change).statusCode(200);
            assertThat(LockLog.stop()).containsExactly("projects");
        }
    }
}
