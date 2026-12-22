package com.projectplanner.label;

import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.LockLog;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class LabelResourceTest {

    @Inject
    EntityManager em;

    private static String path(Account owner) {
        return "/api/orgs/" + owner.orgId() + "/labels";
    }

    private static long label(Account owner, String name, String color) {
        Number id = owner.as().body(Map.of("name", name, "color", color)).post(path(owner)).then().statusCode(201).extract().path("id");
        return id.longValue();
    }

    private static List<String> labelsOf(Account who, long taskId) {
        List<String> names = who.as().get("/api/tasks/" + taskId).then().statusCode(200).extract().path("labels.name");
        return names == null ? List.of() : names;
    }

    private static Response setLabels(Account who, long taskId, List<Long> ids) {
        return who.as().body(Map.of("labelIds", ids)).patch("/api/tasks/" + taskId);
    }

    @Test
    void managersMakeRenameAndDeleteLabels() {
        Account owner = Api.signup("Lara");
        Account manager = Api.signup("Moe");
        Api.addMember(owner, manager, "MANAGER");

        manager.as().body(Map.of("name", " Waiting  for the client ", "color", "ORANGE")).post(path(owner)).then().statusCode(201)
                .body("name", equalTo("Waiting for the client")).body("color", equalTo("ORANGE")).body("taskCount", equalTo(0));
        long bug = label(owner, "bug", "RED");

        // By name, whatever the case.
        owner.as().get(path(owner)).then().statusCode(200).body("name", equalTo(List.of("bug", "Waiting for the client")));

        // Its own name in another case is not taken.
        manager.as().body(Map.of("name", "Bug", "color", "PINK")).put(path(owner) + "/" + bug).then().statusCode(200)
                .body("name", equalTo("Bug")).body("color", equalTo("PINK"));
        manager.as().delete(path(owner) + "/" + bug).then().statusCode(204);
        owner.as().get(path(owner)).then().body("name", equalTo(List.of("Waiting for the client")));
        owner.as().delete(path(owner) + "/" + bug).then().statusCode(404);
    }

    @Test
    void aNameIsTakenWhateverItsCase() {
        Account owner = Api.signup("Nell");
        label(owner, "Bug", "RED");
        long copy = label(owner, "Copy", "BLUE");

        owner.as().body(Map.of("name", " bUG ", "color", "GREY")).post(path(owner)).then().statusCode(409)
                .body("code", equalTo("label_taken")).body("message", equalTo("There is already a label called bUG"));
        owner.as().body(Map.of("name", "BUG", "color", "BLUE")).put(path(owner) + "/" + copy).then().statusCode(409)
                .body("code", equalTo("label_taken"));
        // Another organisation has names of its own.
        label(Api.signup("Olga"), "Bug", "RED");
    }

    @Test
    void refusesWhatIsNotALabel() {
        Account owner = Api.signup("Pia");
        owner.as().body(Map.of("name", "   ", "color", "RED")).post(path(owner)).then().statusCode(400);
        owner.as().body(Map.of("name", "x".repeat(41), "color", "RED")).post(path(owner)).then().statusCode(400);
        owner.as().body(Map.of("name", "Bug")).post(path(owner)).then().statusCode(400).body("code", equalTo("validation_failed"));
        owner.as().body(Map.of("name", "Bug", "color", "#ff0000")).post(path(owner)).then().statusCode(400);
    }

    @Test
    void theTeamReadsTheListAndOnlyManagersChangeIt() {
        Account owner = Api.signup("Quin");
        Account member = Api.signup("Rae");
        Account viewer = Api.signup("Sol");
        Account stranger = Api.signup("Tia");
        long client = Api.createClient(owner, "Client");
        Api.addMember(owner, member, "MEMBER");
        Api.addMember(owner, viewer, "CLIENT", client);
        long bug = label(owner, "Bug", "RED");
        Map<String, Object> body = Map.of("name", "Mine", "color", "RED");

        member.as().get(path(owner)).then().statusCode(200).body("$", hasSize(1));
        member.as().body(body).post(path(owner)).then().statusCode(403);
        member.as().body(body).put(path(owner) + "/" + bug).then().statusCode(403);
        member.as().delete(path(owner) + "/" + bug).then().statusCode(403);

        viewer.as().get(path(owner)).then().statusCode(403);
        viewer.as().body(body).post(path(owner)).then().statusCode(403);
        viewer.as().delete(path(owner) + "/" + bug).then().statusCode(403);

        stranger.as().get(path(owner)).then().statusCode(404);
        stranger.as().body(body).post(path(owner)).then().statusCode(404);
        stranger.as().body(body).put(path(owner) + "/" + bug).then().statusCode(404);
        stranger.as().delete(path(owner) + "/" + bug).then().statusCode(404);
        // And not through an organisation of their own either.
        stranger.as().body(body).put(path(stranger) + "/" + bug).then().statusCode(404);
        stranger.as().delete(path(stranger) + "/" + bug).then().statusCode(404);
        owner.as().get(path(owner)).then().body("name", equalTo(List.of("Bug")));
    }

    @Test
    void aTaskIsCreatedAndChangedWithLabels() {
        Account owner = Api.signup("Uma");
        Account member = Api.signup("Vic");
        Api.addMember(owner, member, "MEMBER");
        long projectId = Api.createProject(owner, "LAB");
        long waiting = label(owner, "Waiting", "ORANGE");
        long bug = label(owner, "bug", "RED");
        long copy = label(owner, "Copy", "BLUE");

        // Sent twice is once, and they come back by name.
        long task = Api.createTask(member, projectId, Map.of("title", "Fix it", "startDate", "2026-03-02", "dueDate", "2026-03-03",
                "labelIds", List.of(waiting, bug, bug)));
        owner.as().get("/api/projects/" + projectId + "/tasks").then().statusCode(200)
                .body("[0].labels.name", equalTo(List.of("bug", "Waiting")))
                .body("[0].labels.color", equalTo(List.of("RED", "ORANGE")));

        // A change that says nothing about labels leaves them, a shift included.
        member.as().body(Map.of("priority", "HIGH")).patch("/api/tasks/" + task).then().statusCode(200)
                .body("task.labels", hasSize(2));
        member.as().body(Map.of("days", 1)).post("/api/tasks/" + task + "/shift").then().statusCode(200).body("task.labels", hasSize(2));

        setLabels(member, task, List.of(copy, bug)).then().statusCode(200).body("task.labels.name", equalTo(List.of("bug", "Copy")));
        // An empty list takes them all off, and a task without labels has no such field.
        setLabels(member, task, List.of()).then().statusCode(200).body("task.labels", nullValue());
        assertThat(labelsOf(owner, task)).isEmpty();
    }

    @Test
    void labelsOfAnotherOrganisationAreRefusedAndNothingChanges() {
        Account owner = Api.signup("Wes");
        Account other = Api.signup("Xia");
        long projectId = Api.createProject(owner, "OWN");
        long bug = label(owner, "Bug", "RED");
        long foreign = label(other, "Foreign", "BLUE");
        long task = Api.createTask(owner, projectId, Map.of("title", "Fix it", "labelIds", List.of(bug)));

        setLabels(owner, task, List.of(bug, foreign)).then().statusCode(400).body("code", equalTo("unknown_label"));
        setLabels(owner, task, List.of(987654321L)).then().statusCode(400).body("code", equalTo("unknown_label"));
        owner.as().body(Map.of("title", "New", "labelIds", List.of(foreign))).post("/api/projects/" + projectId + "/tasks")
                .then().statusCode(400).body("code", equalTo("unknown_label"));
        setLabels(owner, task, LongStream.rangeClosed(1, 21).boxed().toList()).then().statusCode(400)
                .body("code", equalTo("validation_failed"));
        owner.as().body(Map.of("labelIds", Collections.singletonList(null))).patch("/api/tasks/" + task).then().statusCode(400);

        owner.as().get("/api/projects/" + projectId + "/tasks").then().body("$", hasSize(1)).body("[0].labels.name", equalTo(List.of("Bug")));
    }

    @Test
    void aClientViewerSeesTheLabelsOfATaskAndCannotChangeThem() {
        Account owner = Api.signup("Yan");
        Account viewer = Api.signup("Zoe");
        long client = Api.createClient(owner, "Client");
        Api.addMember(owner, viewer, "CLIENT", client);
        long projectId = Api.createProject(owner, "SEEN", client);
        long waiting = label(owner, "Waiting for the client", "ORANGE");
        long task = Api.createTask(owner, projectId, Map.of("title", "Texts", "labelIds", List.of(waiting)));

        assertThat(labelsOf(viewer, task)).containsExactly("Waiting for the client");
        setLabels(viewer, task, List.of()).then().statusCode(403);
        assertThat(labelsOf(viewer, task)).hasSize(1);
    }

    @Test
    void deletingALabelTakesItOffEveryTaskAndTheListSaysHowMany() {
        Account owner = Api.signup("Abe");
        long one = Api.createProject(owner, "ONE");
        long two = Api.createProject(owner, "TWO");
        long bug = label(owner, "Bug", "RED");
        long copy = label(owner, "Copy", "BLUE");
        long first = Api.createTask(owner, one, Map.of("title", "First", "labelIds", List.of(bug, copy)));
        long second = Api.createTask(owner, two, Map.of("title", "Second", "labelIds", List.of(bug)));
        owner.as().get(path(owner)).then().body("find { it.name == 'Bug' }.taskCount", equalTo(2))
                .body("find { it.name == 'Copy' }.taskCount", equalTo(1));
        // A task that is deleted takes its labels along.
        long third = Api.createTask(owner, two, Map.of("title", "Third", "labelIds", List.of(copy)));
        owner.as().delete("/api/tasks/" + third).then().statusCode(204);
        owner.as().get(path(owner)).then().body("find { it.name == 'Copy' }.taskCount", equalTo(1));

        LockLog.start();
        owner.as().delete(path(owner) + "/" + bug).then().statusCode(204);
        assertThat(LockLog.stop()).as("the projects whose tasks lose it are locked").containsExactly("projects");

        assertThat(labelsOf(owner, first)).containsExactly("Copy");
        assertThat(labelsOf(owner, second)).isEmpty();
        owner.as().get("/api/orgs/" + owner.orgId() + "/activity").then().statusCode(200)
                .body("summary", hasItem("Deleted the label Bug, which was on 2 tasks"));
    }

    @Test
    void aCopiedProjectKeepsItsLabels() {
        Account owner = Api.signup("Bev");
        long projectId = Api.createProject(owner, "SRC");
        long bug = label(owner, "Bug", "RED");
        long copy = label(owner, "Copy", "BLUE");
        long parent = Api.createTask(owner, projectId, Map.of("title", "Parent", "labelIds", List.of(bug, copy)));
        Api.createTask(owner, projectId, Map.of("title", "Child", "parentId", parent, "labelIds", List.of(copy)));
        Api.createTask(owner, projectId, Map.of("title", "Plain"));

        Number id = owner.as().body(Map.of("name", "Again", "code", "SRC-2", "startDate", "2026-06-10"))
                .post("/api/projects/" + projectId + "/duplicate").then().statusCode(201).extract().path("id");

        owner.as().get("/api/projects/" + id + "/tasks").then().statusCode(200).body("$", hasSize(3))
                .body("find { it.title == 'Parent' }.labels.id", equalTo(List.of((int) bug, (int) copy)))
                .body("find { it.title == 'Child' }.labels.id", equalTo(List.of((int) copy)))
                .body("find { it.title == 'Plain' }.labels", nullValue());
        owner.as().get(path(owner)).then().body("taskCount", equalTo(List.of(2, 4)));
    }

    // --- at the same moment -----------------------------------------------------------------

    /** Runs all of them at once and gives the answers. */
    private static List<Response> together(List<Callable<Response>> requests) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(requests.size())) {
            List<Response> answers = new ArrayList<>();
            for (Future<Response> answer : executor.invokeAll(requests)) {
                answers.add(answer.get(30, TimeUnit.SECONDS));
            }
            return answers;
        }
    }

    @Test
    void oneOfSeveralCreatesAtTheSameMomentWinsAndTheOthersAreConflicts() throws Exception {
        Account owner = Api.signup("Cas");
        List<Callable<Response>> creates = new ArrayList<>();
        for (String name : List.of("Bug", "bug", "BUG", "buG")) {
            creates.add(() -> owner.as().body(Map.of("name", name, "color", "RED")).post(path(owner)));
        }
        assertThat(together(creates)).extracting(Response::statusCode).containsExactlyInAnyOrder(201, 409, 409, 409);
        owner.as().get(path(owner)).then().body("$", hasSize(1));
    }

    /**
     * The unique constraint on its own: another transaction has written the label without the
     * organisation's lock and is not committed, so the check for a taken name does not see it
     * and the request goes on to its insert, which waits there.
     */
    @Test
    void theConstraintAnswersWithAConflictToo() throws Exception {
        Account owner = Api.signup("Dov");
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            QuarkusTransaction.begin();
            Future<Response> answer;
            try {
                em.createNativeQuery("insert into labels (organisation_id, name, name_key, color, created_at) "
                        + "values (?1, 'Bug', 'bug', 'RED', current_timestamp)").setParameter(1, owner.orgId()).executeUpdate();
                answer = executor.submit(() -> owner.as().body(Map.of("name", "BUG", "color", "RED")).post(path(owner)));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (((Number) em.createNativeQuery("select count(*) from information_schema.sessions "
                        + "where session_id <> session_id() and lower(executing_statement) like 'insert into labels%'")
                        .getSingleResult()).intValue() == 0) {
                    assertThat(answer.isDone()).as("the request answered before it had to wait for the other insert").isFalse();
                    assertThat(System.nanoTime()).as("the request never reached its insert").isLessThan(deadline);
                    Thread.sleep(10);
                }
                QuarkusTransaction.commit();
            } finally {
                if (QuarkusTransaction.isActive()) {
                    QuarkusTransaction.rollback();
                }
            }
            answer.get(10, TimeUnit.SECONDS).then().statusCode(409).body("code", equalTo("label_taken"));
        }
    }

    @Test
    void twoChangesToTheLabelsOfOneTaskDoNotMix() throws Exception {
        Account owner = Api.signup("Eli");
        long projectId = Api.createProject(owner, "MIX");
        long a = label(owner, "A", "RED");
        long b = label(owner, "B", "BLUE");
        long c = label(owner, "C", "GREEN");
        long d = label(owner, "D", "PINK");
        long task = Api.createTask(owner, projectId, Map.of("title", "Contested"));

        LockLog.start();
        setLabels(owner, task, List.of(a)).then().statusCode(200);
        assertThat(LockLog.stop()).containsExactly("projects");
        for (int round = 0; round < 5; round++) {
            assertThat(together(List.of(() -> setLabels(owner, task, List.of(a, b)), () -> setLabels(owner, task, List.of(c, d)))))
                    .extracting(Response::statusCode).containsOnly(200);
            assertThat(labelsOf(owner, task)).isIn(List.of("A", "B"), List.of("C", "D"));
        }
    }

    @Test
    void aLabelDeletedWhileItIsPutOnATaskIsNeverAServerError() throws Exception {
        Account owner = Api.signup("Fay");
        long projectId = Api.createProject(owner, "GONE");
        long task = Api.createTask(owner, projectId, Map.of("title", "Contested"));
        for (int round = 0; round < 8; round++) {
            long label = label(owner, "Short lived", "RED");
            List<Response> answers = together(List.of(() -> setLabels(owner, task, List.of(label)),
                    () -> owner.as().delete(path(owner) + "/" + label)));
            assertThat(answers.getFirst().statusCode()).isIn(Set.of(200, 400));
            assertThat(answers.getLast().statusCode()).isEqualTo(204);
            assertThat(labelsOf(owner, task)).isEmpty();
        }
    }
}
