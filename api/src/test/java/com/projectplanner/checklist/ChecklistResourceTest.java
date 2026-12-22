package com.projectplanner.checklist;

import com.projectplanner.activity.ActivityEntry;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class ChecklistResourceTest {

    private static ValidatableResponse add(Account who, long taskId, String... texts) {
        return who.as().body(Map.of("items", List.of(texts).stream().map(t -> Map.of("text", t)).toList()))
                .post("/api/tasks/" + taskId + "/checklist").then();
    }

    private static List<Long> added(Account who, long taskId, String... texts) {
        return add(who, taskId, texts).statusCode(201).extract().jsonPath().getList("id", Long.class);
    }

    private static ValidatableResponse list(Account who, long taskId) {
        return who.as().get("/api/tasks/" + taskId + "/checklist").then();
    }

    private static ValidatableResponse change(Account who, long itemId, Map<String, Object> body) {
        return who.as().body(body).patch("/api/checklist-items/" + itemId).then();
    }

    private static ValidatableResponse move(Account who, long itemId, int position) {
        return who.as().body(Map.of("position", position)).post("/api/checklist-items/" + itemId + "/move").then();
    }

    private static ValidatableResponse remove(Account who, long itemId) {
        return who.as().delete("/api/checklist-items/" + itemId).then();
    }

    private static List<Integer> positions(long taskId) {
        return QuarkusTransaction.requiringNew().call(() -> ChecklistItem.forTask(taskId).stream().map(i -> i.position).toList());
    }

    /** Runs all of them at the same moment and gives their answers. */
    private static <T> List<T> atOnce(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> answers = new ArrayList<>();
            for (Callable<T> call : calls) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> answer : answers) {
                results.add(answer.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void addsTicksChangesMovesAndRemoves() {
        Account owner = Api.signup("Cleo Owner");
        Account member = Api.signup("Mo Member");
        Api.addMember(owner, member, "MEMBER");
        long taskId = Api.createTask(owner, Api.createProject(owner, "LIST"), Map.of("title", "Wrap up"));
        list(owner, taskId).statusCode(200).body("$", hasSize(0));

        long invoice = added(member, taskId, "  Send the\ninvoice ").getFirst();
        List<Long> more = added(owner, taskId, "Tell the client", "Archive the folder");
        list(owner, taskId).body("text", contains("Send the invoice", "Tell the client", "Archive the folder"))
                .body("done", contains(false, false, false));

        change(member, invoice, Map.of("done", true)).statusCode(200).body("done", equalTo(true))
                .body("text", equalTo("Send the invoice")).body("doneById", equalTo((int) member.userId()))
                .body("doneByName", equalTo("Mo Member")).body("doneAt", notNullValue());
        // The same tick from somebody who had not seen the first one: still Mo's.
        change(owner, invoice, Map.of("done", true)).statusCode(200).body("doneByName", equalTo("Mo Member"));
        // Another text leaves the tick alone.
        change(owner, invoice, Map.of("text", "Send the last invoice")).statusCode(200)
                .body("text", equalTo("Send the last invoice")).body("done", equalTo(true)).body("doneByName", equalTo("Mo Member"));
        owner.as().get("/api/tasks/" + taskId).then().body("checklistDone", equalTo(1)).body("checklistTotal", equalTo(3));

        change(owner, invoice, Map.of("done", false)).statusCode(200).body("done", equalTo(false))
                .body("doneById", nullValue()).body("doneAt", nullValue());

        move(owner, more.get(1), 0).statusCode(200).body("text", contains("Archive the folder", "Send the last invoice", "Tell the client"));
        // Past the end is the end.
        move(member, more.get(1), 99).statusCode(200).body("text", contains("Send the last invoice", "Tell the client", "Archive the folder"));

        remove(member, more.get(0)).statusCode(204);
        remove(member, more.get(0)).statusCode(404);
        // After the gap the deleted item left, a new one still goes to the end.
        added(owner, taskId, "Lunch");
        list(owner, taskId).body("text", contains("Send the last invoice", "Archive the folder", "Lunch"));
        assertThat(positions(taskId)).doesNotHaveDuplicates();
    }

    @Test
    void theCountsAreOnEveryAnswerWithATaskAndNothingElseOfThePlanMoves() {
        Account owner = Api.signup("Cora Counts");
        long projectId = Api.createProject(owner, "COUNTS");
        long parent = Api.createTask(owner, projectId, Map.of("title", "Parent"));
        long child = Api.createTask(owner, projectId, Map.of("title", "Child", "parentId", parent));
        String plan = owner.as().get("/api/projects/" + projectId + "/health").then().statusCode(200).extract().asString();

        change(owner, added(owner, parent, "a", "b").getFirst(), Map.of("done", true)).statusCode(200);
        added(owner, child, "c");

        owner.as().get("/api/projects/" + projectId + "/tasks").then()
                .body("find { it.title == 'Parent' }.checklistDone", equalTo(1)).body("find { it.title == 'Parent' }.checklistTotal", equalTo(2))
                .body("find { it.title == 'Child' }.checklistDone", equalTo(0)).body("find { it.title == 'Child' }.checklistTotal", equalTo(1));
        owner.as().get("/api/tasks/" + parent + "/subtasks").then().body("[0].checklistTotal", equalTo(1));
        assertThat(owner.as().get("/api/projects/" + projectId + "/health").then().extract().asString()).isEqualTo(plan);

        // A task with open items can be done, and the answer to that has the counts too.
        owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + parent).then().statusCode(200)
                .body("task.status", equalTo("DONE")).body("task.checklistDone", equalTo(1)).body("task.checklistTotal", equalTo(2));
        // And the items go with their task.
        owner.as().delete("/api/tasks/" + parent).then().statusCode(204);
        assertThat(QuarkusTransaction.requiringNew().call(() -> ChecklistItem.count("taskId in ?1", List.of(parent, child)))).isZero();
    }

    @Test
    void refusesWhatDoesNotFit() {
        Account owner = Api.signup("Lim Owner");
        long taskId = Api.createTask(owner, Api.createProject(owner, "LIMITS"), Map.of("title", "Full"));
        add(owner, taskId).statusCode(400).body("code", equalTo("validation_failed"));
        add(owner, taskId, "fine", " \n ").statusCode(400).body("errors[0].field", equalTo("text"));
        add(owner, taskId, "x".repeat(501)).statusCode(400).body("errors[0].field", equalTo("text"));
        owner.as().body("{\"items\": [null]}").post("/api/tasks/" + taskId + "/checklist").then().statusCode(400);
        list(owner, taskId).body("$", hasSize(0));

        String[] many = IntStream.range(0, 99).mapToObj(i -> "Item " + i).toArray(String[]::new);
        long first = added(owner, taskId, many).getFirst();
        // Two do not fit any more, and not even the first of them is added.
        add(owner, taskId, "one", "two").statusCode(409).body("code", equalTo("checklist_full")).body("message", containsString("one more"));
        list(owner, taskId).body("$", hasSize(99));
        added(owner, taskId, "x".repeat(500));
        add(owner, taskId, "three").statusCode(409).body("message", containsString("full"));

        change(owner, first, Map.of("text", "")).statusCode(400).body("errors[0].field", equalTo("text"));
        change(owner, first, Map.of("text", " \t\n")).statusCode(400);
        change(owner, first, Map.of("text", "x".repeat(501))).statusCode(400);
        change(owner, first, Map.of()).statusCode(200).body("text", equalTo("Item 0"));
        move(owner, first, -1).statusCode(400).body("errors[0].field", equalTo("position"));
    }

    @Test
    void clientViewersSeeItAndCannotTouchItAndStrangersDoNotKnowIt() {
        Account owner = Api.signup("Vera Owner");
        long clientId = Api.createClient(owner, "Acme");
        long projectId = Api.createProject(owner, "SEEN", clientId);
        long taskId = Api.createTask(owner, projectId, Map.of("title", "Review"));
        long itemId = added(owner, taskId, "Read the draft", "Sign it").getFirst();

        Account viewer = Api.signup("Cal Client");
        Api.addMember(owner, viewer, "CLIENT", clientId);
        list(viewer, taskId).statusCode(200).body("text", contains("Read the draft", "Sign it"));
        viewer.as().get("/api/tasks/" + taskId).then().statusCode(200).body("checklistTotal", equalTo(2));

        Account otherClient = Api.signup("Ola Client");
        Api.addMember(owner, otherClient, "CLIENT", Api.createClient(owner, "Globex"));
        Account stranger = Api.signup("Stan Stranger");
        for (Account who : List.of(viewer, otherClient, stranger)) {
            int refused = who == viewer ? 403 : 404;
            add(who, taskId, "Mine").statusCode(refused);
            change(who, itemId, Map.of("done", true)).statusCode(refused);
            change(who, itemId, Map.of("text", "Mine")).statusCode(refused);
            move(who, itemId, 1).statusCode(refused);
            remove(who, itemId).statusCode(refused);
        }
        list(otherClient, taskId).statusCode(404);
        list(stranger, taskId).statusCode(404);
        list(owner, taskId).body("text", contains("Read the draft", "Sign it")).body("done", contains(false, false));

        list(owner, 999_999_999).statusCode(404);
        change(owner, 999_999_999, Map.of("done", true)).statusCode(404).body("message", equalTo("Checklist item not found"));
        move(owner, 999_999_999, 0).statusCode(404);
    }

    @Test
    void peopleWhoAddAtOnceNeverShareAPlaceAndNeverPassTheLimit() throws Exception {
        Account owner = Api.signup("Ada Atonce");
        long taskId = Api.createTask(owner, Api.createProject(owner, "RACE"), Map.of("title", "Race"));
        added(owner, taskId, IntStream.range(0, 90).mapToObj(i -> "Item " + i).toArray(String[]::new));
        List<Callable<Integer>> adds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String name = "Late " + i;
            adds.add(() -> add(owner, taskId, name + "a", name + "b").extract().statusCode());
        }
        // Room for ten, twelve asked for: five of the six fit.
        assertThat(atOnce(adds)).containsExactlyInAnyOrder(201, 201, 201, 201, 201, 409);
        assertThat(positions(taskId)).containsExactlyElementsOf(IntStream.range(0, 100).boxed().toList());
    }

    @Test
    void movesTicksAndRemovalsAtOnceAllCount() throws Exception {
        Account owner = Api.signup("Mia Atonce");
        long taskId = Api.createTask(owner, Api.createProject(owner, "MOVES"), Map.of("title", "Busy"));
        List<Long> ids = added(owner, taskId, "a", "b", "c", "d", "e", "f", "g", "h");
        for (int round = 0; round < 5; round++) {
            boolean done = round % 2 == 0;
            List<Callable<Integer>> calls = new ArrayList<>();
            // A move renumbers every item. It must not write back a tick as it was before.
            calls.add(() -> move(owner, ids.get(0), 5).extract().statusCode());
            calls.add(() -> move(owner, ids.get(5), 0).extract().statusCode());
            calls.add(() -> move(owner, ids.get(3), 2).extract().statusCode());
            for (int i = 0; i < 4; i++) {
                long id = ids.get(i);
                calls.add(() -> change(owner, id, Map.of("done", done)).extract().statusCode());
            }
            assertThat(atOnce(calls)).containsOnly(200);
            assertThat(positions(taskId)).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
            owner.as().get("/api/tasks/" + taskId).then().body("checklistDone", equalTo(done ? 4 : 0));
        }
        assertThat(atOnce(List.of(
                () -> remove(owner, ids.get(6)).extract().statusCode(),
                () -> move(owner, ids.get(7), 0).extract().statusCode(),
                () -> added(owner, taskId, "i").size()))).containsExactlyInAnyOrder(204, 200, 1);
        assertThat(positions(taskId)).hasSize(8).doesNotHaveDuplicates();
    }

    @Test
    void theActivityLogStaysQuiet() {
        Account owner = Api.signup("Quinn Quiet");
        long projectId = Api.createProject(owner, "QUIET");
        long taskId = Api.createTask(owner, projectId, Map.of("title", "Quiet"));
        long before = QuarkusTransaction.requiringNew().call(() -> ActivityEntry.count("projectId", projectId));
        long itemId = added(owner, taskId, "Tick me", "Leave me").getFirst();
        change(owner, itemId, Map.of("done", true)).statusCode(200);
        move(owner, itemId, 1).statusCode(200);
        remove(owner, itemId).statusCode(204);
        assertThat(QuarkusTransaction.requiringNew().call(() -> ActivityEntry.count("projectId", projectId))).isEqualTo(before);
    }

    @Test
    void aCopiedProjectHasTheItemsInOrderWithNothingTicked() {
        Account owner = Api.signup("Dora Duplicate");
        long projectId = Api.createProject(owner, "TEMPLATE");
        long parent = Api.createTask(owner, projectId, Map.of("title", "Go live"));
        long child = Api.createTask(owner, projectId, Map.of("title", "DNS", "parentId", parent));
        Api.createTask(owner, projectId, Map.of("title", "Nothing to tick"));
        List<Long> ids = added(owner, parent, "Backup", "Switch", "Tell everybody");
        move(owner, ids.get(2), 0).statusCode(200);
        change(owner, ids.get(0), Map.of("done", true)).statusCode(200);
        added(owner, child, "Lower the TTL");

        Number copy = owner.as().body(Map.of("name", "Next one", "code", "NEXT", "startDate", "2026-06-10"))
                .post("/api/projects/" + projectId + "/duplicate").then().statusCode(201).extract().path("id");
        var tasks = owner.as().get("/api/projects/" + copy + "/tasks").then()
                .body("find { it.title == 'Go live' }.checklistDone", equalTo(0)).body("find { it.title == 'Go live' }.checklistTotal", equalTo(3))
                .body("find { it.title == 'Nothing to tick' }.checklistTotal", equalTo(0)).extract().jsonPath();
        list(owner, tasks.getLong("find { it.title == 'Go live' }.id")).body("text", contains("Tell everybody", "Backup", "Switch"))
                .body("done", contains(false, false, false)).body("doneById", contains(nullValue(), nullValue(), nullValue()));
        list(owner, tasks.getLong("find { it.title == 'DNS' }.id")).body("text", contains("Lower the TTL"));
        // The source keeps its tick.
        list(owner, parent).body("done", contains(false, true, false)).body("$", not(hasSize(0)));
    }
}
