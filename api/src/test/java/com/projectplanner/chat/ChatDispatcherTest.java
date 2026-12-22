package com.projectplanner.chat;

import com.projectplanner.notification.Notification;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.schedule.WorkCalendar;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.StubChat;
import com.projectplanner.support.TestClock;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/** What the channels hear, when, and what happens when a chat does not take it. */
@QuarkusTest
class ChatDispatcherTest {

    /** Monday of last week: a week that is over, so every day of it can take time. */
    private static final LocalDate WEEK = WorkCalendar.weekStart(LocalDate.now(ZoneOffset.UTC)).minusWeeks(1);

    @Inject
    ChatDispatcher dispatcher;

    @Inject
    ChatPoster poster;

    @BeforeEach
    @AfterEach
    void nothingWaits() {
        TestClock.reset();
        QuarkusTransaction.requiringNew().run(() -> ChatMessage.deleteAll());
    }

    private static void finish(Account who, long taskId) {
        status(who, taskId, "DONE");
    }

    private static void status(Account who, long taskId, String status) {
        who.as().body(Map.of("status", status)).patch("/api/tasks/" + taskId).then().statusCode(200);
    }

    /** A task per title, each done, which is a line per title for the channels that want them. */
    private static void finishTasks(Account owner, long projectId, String... titles) {
        for (String title : titles) {
            finish(owner, Api.createTask(owner, projectId, Map.of("title", title)));
        }
    }

    private static long waiting(long channelId) {
        return QuarkusTransaction.requiringNew().call(() -> ChatMessage.count("channelId", channelId));
    }

    private static ChatChannel channel(long id) {
        return QuarkusTransaction.requiringNew().call(() -> ChatChannel.findById(id));
    }

    // --- what is said ------------------------------------------------------------------------

    @Test
    void aFinishedTaskAndAReachedMilestoneAreOneLineEach() {
        Account owner = Api.signup("Nora Finch");
        long projectId = Api.createProject(owner, "SAY");
        String address = Chats.slack();
        Chats.add(owner, "SLACK", address, null);
        long task = Api.createTask(owner, projectId, Map.of("title", "Q&A <!channel>"));
        long milestone = Api.createTask(owner, projectId, Map.of("title", "Launch", "milestone", true));
        owner.as().body(Map.of("title", "Q&A <!channel> now")).patch("/api/tasks/" + task).then().statusCode(200);
        status(owner, task, "IN_PROGRESS");
        finish(owner, task);
        finish(owner, task);
        finish(owner, milestone);
        assertThat(StubChat.at(address)).as("nothing is sent by the request itself").isEmpty();

        assertThat(dispatcher.run()).isEqualTo(2);
        assertThat(StubChat.linesAt(address)).containsExactly("Nora Finch finished Q&amp;A &lt;!channel&gt; now in Project SAY",
                "Milestone reached in Project SAY: Launch");
        assertThat(StubChat.at(address).getFirst().text()).endsWith("\nhttp://planner.test/projects/" + projectId + "/list?task=" + task
                + "&amp;org=" + owner.orgId());
        assertThat(dispatcher.run()).as("nothing is sent twice").isZero();
        assertThat(StubChat.at(address)).hasSize(2);
        owner.as().get(Chats.path(owner)).then().body("channels[0].lastSuccessAt", notNullValue()).body("channels[0].lastFailure", nullValue());
    }

    @Test
    void severalTasksFinishedAtOnceAreOneLine() {
        Account owner = Api.signup("Bea Bulk");
        long projectId = Api.createProject(owner, "BULKDONE");
        String all = Chats.slack();
        String milestones = Chats.slack();
        Chats.add(owner, "SLACK", all, null);
        Chats.add(owner, "SLACK", milestones, null, "MILESTONE_REACHED");
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            ids.add(Api.createTask(owner, projectId, Map.of("title", "Step " + i)));
        }
        long launch = Api.createTask(owner, projectId, Map.of("title", "Launch", "milestone", true));

        List<Long> chosen = new ArrayList<>(ids);
        chosen.add(launch);
        String bulk = "/api/projects/" + projectId + "/tasks/bulk";
        owner.as().body(Map.of("taskIds", chosen, "status", "IN_PROGRESS")).post(bulk).then().statusCode(200);
        assertThat(dispatcher.run()).as("only what is done is announced").isZero();
        finish(owner, ids.getFirst());
        dispatcher.run();
        long before = StubChat.at(all).size();

        owner.as().body(Map.of("taskIds", chosen, "status", "DONE")).post(bulk).then().statusCode(200);
        dispatcher.run();
        // The one that was done already is not said again.
        assertThat(StubChat.linesAt(all).stream().skip(before)).containsExactly("Milestone reached in Project BULKDONE: Launch",
                "Bea Bulk finished 6 tasks in Project BULKDONE: Step 2, Step 3, Step 4, Step 5, Step 6 and 1 more");
        assertThat(StubChat.linesAt(milestones)).containsExactly("Milestone reached in Project BULKDONE: Launch");

        long last = Api.createTask(owner, projectId, Map.of("title", "Extra"));
        owner.as().body(Map.of("taskIds", List.of(last), "status", "DONE")).post(bulk).then().statusCode(200);
        dispatcher.run();
        assertThat(StubChat.linesAt(all).getLast()).isEqualTo("Bea Bulk finished Extra in Project BULKDONE");
    }

    @Test
    void aChannelHearsWhatItTickedAboutItsProjectAndOneForAllHearsAll() {
        Account owner = Api.signup("Sid");
        long one = Api.createProject(owner, "ONE");
        long two = Api.createProject(owner, "TWO");
        String all = Chats.discord();
        String onlyOne = Chats.mattermost();
        String milestones = Chats.slack();
        String elsewhere = Chats.slack();
        Chats.add(owner, "DISCORD", all, null);
        Chats.add(owner, "MATTERMOST", onlyOne, one);
        Chats.add(owner, "SLACK", milestones, null, "MILESTONE_REACHED");
        Chats.add(Api.signup("Else"), "SLACK", elsewhere, null);
        finishTasks(owner, one, "First");
        finishTasks(owner, two, "Second");

        dispatcher.run();
        assertThat(StubChat.linesAt(all)).containsExactly("Sid finished First in Project ONE", "Sid finished Second in Project TWO");
        assertThat(StubChat.linesAt(onlyOne)).containsExactly("Sid finished First in Project ONE");
        assertThat(StubChat.at(milestones)).isEmpty();
        assertThat(StubChat.at(elsewhere)).as("another organisation").isEmpty();
    }

    @Test
    void aBudgetIsAnnouncedOncePerCrossingHoweverManyPeopleHearOfIt() {
        Account owner = Api.signup("Bud");
        Account manager = Api.signup("Bex");
        Account member = Api.signup("Bo");
        Api.addMember(owner, manager, "MANAGER");
        Api.addMember(owner, member, "MEMBER");
        String hours = Chats.slack();
        String money = Chats.slack();
        Chats.add(owner, "SLACK", hours, null);
        Chats.add(owner, "SLACK", money, null, "MONEY_BUDGET");
        Number projectId = owner.as().body(Map.of("name", "Portal", "code", "PRT", "status", "ACTIVE", "budgetHours", 10,
                        "budgetAmount", 1000, "hourlyRate", 100)).post("/api/orgs/" + owner.orgId() + "/projects")
                .then().statusCode(201).extract().path("id");
        for (int minutes : new int[] {480, 60, 60, 60}) {
            member.as().body(Map.of("projectId", projectId, "date", WEEK.toString(), "minutes", minutes, "billable", true))
                    .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);
        }
        dispatcher.run();
        assertThat(StubChat.linesAt(hours)).filteredOn(l -> l.contains("budget")).containsExactly(
                "Portal has used 80% of its hours budget: 8 of 10 hours", "Portal has used 100% of its hours budget: 10 of 10 hours");
        assertThat(StubChat.linesAt(money)).hasSize(2).allMatch(l -> l.contains("of its money budget: "));
        assertThat(StubChat.at(money).getFirst().text()).contains("/projects/" + projectId + "/overview?org=");
    }

    @Test
    void aBudgetAndAScheduleAreAnnouncedWhenNobodyWantsToBeNotified() {
        Account owner = Api.signup("Quinn");
        owner.as().body(Map.of("preferences", List.of(Map.of("type", "BUDGET_ALERT", "delivery", "OFF"),
                Map.of("type", "SCHEDULE_ALERT", "delivery", "OFF")))).put("/api/me/notification-preferences").then().statusCode(200);
        String address = Chats.slack();
        Chats.add(owner, "SLACK", address, null, "HOURS_BUDGET", "SCHEDULE");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Number projectId = owner.as().body(Map.of("name", "Quiet", "code", "QUI", "status", "ACTIVE", "budgetHours", 1,
                        "startDate", today.minusDays(30).toString(), "endDate", today.plusDays(20).toString()))
                .post("/api/orgs/" + owner.orgId() + "/projects").then().statusCode(201).extract().path("id");
        long task = Api.createTask(owner, projectId.longValue(), Map.of("title", "Last", "startDate", today.plusDays(24).toString(),
                "dueDate", today.plusDays(25).toString()));
        owner.as().body(Map.of("dueDate", today.plusDays(26).toString())).patch("/api/tasks/" + task).then().statusCode(200);
        owner.as().body(Map.of("projectId", projectId, "date", WEEK.toString(), "minutes", 50))
                .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);

        dispatcher.run();
        assertThat(StubChat.linesAt(address)).contains(
                "Quiet now ends on " + today.plusDays(25) + ", after its end date of " + today.plusDays(20),
                "Quiet has used 83% of its hours budget: 0.83 of 1 hours");
        assertThat(StubChat.linesAt(address)).filteredOn(l -> l.contains("now ends on")).hasSize(1);
        long notified = QuarkusTransaction.requiringNew().call(() -> Notification.count("userId = ?1 and type in ?2", owner.userId(),
                List.of(NotificationType.BUDGET_ALERT, NotificationType.SCHEDULE_ALERT)));
        assertThat(notified).isZero();
    }

    @Test
    void aSubmittedWeekIsForChannelsOfAllProjects() {
        Account owner = Api.signup("Walt");
        long projectId = Api.createProject(owner, "WEEK");
        String all = Chats.slack();
        String ofProject = Chats.slack();
        Chats.add(owner, "SLACK", all, null, "TIMESHEET_SUBMITTED");
        Chats.add(owner, "SLACK", ofProject, projectId);
        owner.as().body(Map.of("projectId", projectId, "date", WEEK.toString(), "minutes", 60))
                .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);
        owner.as().body(Map.of("weekStart", WEEK.toString())).post("/api/orgs/" + owner.orgId() + "/timesheets/submit").then().statusCode(200);
        dispatcher.run();
        assertThat(StubChat.linesAt(all)).containsExactly("Walt submitted their timesheet for the week of " + WEEK);
        assertThat(StubChat.at(all).getFirst().text()).contains("http://planner.test/approvals?org=" + owner.orgId());
        assertThat(StubChat.at(ofProject)).isEmpty();
    }

    @Test
    void whatIsRolledBackIsNotSaid() {
        Account owner = Api.signup("Rob");
        long projectId = Api.createProject(owner, "RBK");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        QuarkusTransaction.begin();
        poster.post(owner.orgId(), projectId, List.of(new ChatPoster.Line(ChatEvent.TASK_DONE, "Never happened", "/")));
        QuarkusTransaction.rollback();
        assertThat(waiting(id)).isZero();
        dispatcher.run();
        assertThat(StubChat.at(address)).isEmpty();
    }

    @Test
    void whatTheChannelNoLongerWantsIsNotSentAnyMore() {
        Account owner = Api.signup("Uma");
        long projectId = Api.createProject(owner, "UNT");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        String path = Chats.path(owner) + "/" + id;
        finishTasks(owner, projectId, "Unticked");
        owner.as().body(Map.of("events", List.of("SCHEDULE"))).patch(path).then().statusCode(200);
        assertThat(dispatcher.run()).isZero();
        assertThat(waiting(id)).isZero();

        // Paused: what waited is dropped and does not come out later.
        owner.as().body(Map.of("events", List.of("TASK_DONE"))).patch(path).then().statusCode(200);
        finishTasks(owner, projectId, "Before the pause");
        owner.as().body(Map.of("active", false)).patch(path).then().statusCode(200);
        finishTasks(owner, projectId, "During the pause");
        owner.as().body(Map.of("active", true)).patch(path).then().statusCode(200);
        finishTasks(owner, projectId, "After the pause");
        assertThat(dispatcher.run()).isEqualTo(1);
        assertThat(StubChat.linesAt(address)).containsExactly("Uma finished After the pause in Project UNT");

        finishTasks(owner, projectId, "Removed");
        owner.as().delete(path).then().statusCode(204);
        assertThat(waiting(id)).isZero();
    }

    // --- when it does not arrive ---------------------------------------------------------------

    @Test
    void aChatThatAsksForAPauseGetsIt() {
        Account owner = Api.signup("Pau");
        long projectId = Api.createProject(owner, "PAU");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        finishTasks(owner, projectId, "One", "Two");
        StubChat.answer(address, new StubChat.Answer(429, "300", null));
        Instant start = Instant.now();
        TestClock.fix(start);
        assertThat(dispatcher.run()).isZero();
        assertThat(StubChat.at(address)).as("the second line is not tried after the first was turned away").hasSize(1);
        StubChat.answer(address, 200);

        TestClock.fix(start.plusSeconds(299));
        assertThat(dispatcher.run()).isZero();
        assertThat(StubChat.at(address)).hasSize(1);
        TestClock.fix(start.plusSeconds(301));
        assertThat(dispatcher.run()).isEqualTo(2);
        assertThat(StubChat.linesAt(address)).containsExactly("Pau finished One in Project PAU", "Pau finished One in Project PAU",
                "Pau finished Two in Project PAU");
        assertThat(channel(id).lastFailure).isNull();
    }

    @Test
    void aBrokenChatIsTriedAgainWithLongerPausesAndThenGivenUp() {
        Account owner = Api.signup("Ben");
        long projectId = Api.createProject(owner, "BRK");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        finishTasks(owner, projectId, "One", "Two");
        StubChat.answer(address, 503);
        Instant now = Instant.now();
        TestClock.fix(now);
        dispatcher.run();
        int calls = 1;
        for (int minutes : new int[] {1, 2, 4, 8, 16}) {
            now = now.plus(Duration.ofMinutes(minutes));
            TestClock.fix(now.minusSeconds(1));
            dispatcher.run();
            assertThat(StubChat.at(address)).as("before %d minutes", minutes).hasSize(calls);
            assertThat(waiting(id)).isEqualTo(2);
            TestClock.fix(now.plusSeconds(1));
            now = now.plusSeconds(1);
            dispatcher.run();
            assertThat(StubChat.at(address)).as("after %d minutes", minutes).hasSize(++calls);
        }
        assertThat(waiting(id)).as("both waited through every try").isZero();
        assertThat(channel(id).active).isTrue();
        assertThat(channel(id).lastFailure).isEqualTo(ChatFailure.SERVER_ERROR);

        // It comes back, and what happens from now on is said.
        StubChat.answer(address, 200);
        finishTasks(owner, projectId, "Three");
        TestClock.fix(now.plus(Duration.ofMinutes(17)));
        assertThat(dispatcher.run()).isEqualTo(1);
        assertThat(channel(id).lastFailure).isNull();
    }

    @Test
    void aWebhookThatIsGoneSwitchesTheChannelOff() {
        for (int status : new int[] {404, 410}) {
            Account owner = Api.signup("Gus");
            long projectId = Api.createProject(owner, "GONE");
            String address = Chats.slack();
            long id = Chats.add(owner, "SLACK", address, null);
            finishTasks(owner, projectId, "One", "Two");
            StubChat.answer(address, status);
            assertThat(dispatcher.run()).isZero();
            assertThat(StubChat.at(address)).hasSize(1);
            assertThat(waiting(id)).isZero();
            owner.as().get(Chats.path(owner)).then().body("channels[0].active", equalTo(false))
                    .body("channels[0].lastFailure", equalTo("REMOVED")).body("channels[0].lastFailureAt", notNullValue());
            finishTasks(owner, projectId, "Three");
            assertThat(waiting(id)).isZero();
        }
    }

    @Test
    void aMessageTheChatRefusesIsDroppedAndTheNextOneTried() {
        Account owner = Api.signup("Ray");
        long projectId = Api.createProject(owner, "REF");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        finishTasks(owner, projectId, "One", "Two");
        StubChat.answer(address, 400);
        dispatcher.run();
        assertThat(StubChat.at(address)).hasSize(2);
        assertThat(waiting(id)).isZero();
        assertThat(channel(id).active).isTrue();
        assertThat(channel(id).lastFailure).isEqualTo(ChatFailure.REFUSED);
    }

    @Test
    void anOutcomeOfTheOldAddressSaysNothingAboutTheNewOne() throws Exception {
        Account owner = Api.signup("Nia");
        long projectId = Api.createProject(owner, "NEW");
        String old = Chats.slack();
        String fresh = Chats.slack();
        long id = Chats.add(owner, "SLACK", old, null);
        finishTasks(owner, projectId, "One");
        CountDownLatch answer = new CountDownLatch(1);
        StubChat.answer(old, new StubChat.Answer(404, null, answer));
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> round = pool.submit(dispatcher::run);
            StubChat.awaitCall(old);
            owner.as().body(Map.of("address", fresh)).patch(Chats.path(owner) + "/" + id).then().statusCode(200);
            answer.countDown();
            round.get(20, TimeUnit.SECONDS);
        }
        assertThat(channel(id).active).isTrue();
        assertThat(channel(id).lastFailure).isNull();
        dispatcher.run();
        assertThat(StubChat.linesAt(fresh)).containsExactly("Nia finished One in Project NEW");
    }

    @Test
    void anOldLineIsNotWorthSending() {
        Account owner = Api.signup("Old");
        String address = Chats.slack();
        Chats.add(owner, "SLACK", address, null);
        finishTasks(owner, Api.createProject(owner, "OLD"), "Yesterday");
        TestClock.fix(Instant.now().plus(Duration.ofHours(25)));
        assertThat(dispatcher.run()).isZero();
        assertThat(StubChat.at(address)).isEmpty();
    }

    // --- side by side ----------------------------------------------------------------------------

    @Test
    void aChatThatHangsHoldsUpNoRequestAndIsNotAskedTwice() throws Exception {
        Account owner = Api.signup("Hal");
        long projectId = Api.createProject(owner, "HNG");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        finishTasks(owner, projectId, "One");
        CountDownLatch answer = new CountDownLatch(1);
        StubChat.answer(address, new StubChat.Answer(200, null, answer));
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> round = pool.submit(dispatcher::run);
            StubChat.awaitCall(address);
            // The call is open, and neither the channel's row nor the lines are locked by it.
            finishTasks(owner, projectId, "Two");
            owner.as().body(Map.of("name", "#renamed")).patch(Chats.path(owner) + "/" + id).then().statusCode(200);
            // Another instance leaves the channel alone while its line is claimed, so the order stays.
            assertThat(dispatcher.run()).isZero();
            assertThat(StubChat.at(address)).hasSize(1);
            assertThat(round.isDone()).isFalse();
            answer.countDown();
            assertThat(round.get(20, TimeUnit.SECONDS)).isEqualTo(1);
        }
        assertThat(channel(id).name).as("the outcome does not undo the change").isEqualTo("#renamed");
        assertThat(dispatcher.run()).isEqualTo(1);
        assertThat(StubChat.linesAt(address)).containsExactly("Hal finished One in Project HNG", "Hal finished Two in Project HNG");
    }

    @Test
    void severalRunsAtOnceSendEveryLineOnce() throws Exception {
        Account owner = Api.signup("Sam");
        long projectId = Api.createProject(owner, "RUN");
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            addresses.add(Chats.slack());
            Chats.add(owner, "SLACK", addresses.get(i), null);
        }
        finishTasks(owner, projectId, "One", "Two", "Three");
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            List<Future<Integer>> rounds = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                rounds.add(pool.submit(dispatcher::run));
            }
            int sent = 0;
            for (Future<Integer> round : rounds) {
                sent += round.get(30, TimeUnit.SECONDS);
            }
            sent += dispatcher.run();
            assertThat(sent).isEqualTo(12);
        }
        for (String address : addresses) {
            assertThat(StubChat.linesAt(address)).containsExactly("Sam finished One in Project RUN", "Sam finished Two in Project RUN",
                    "Sam finished Three in Project RUN");
        }
    }

    @Test
    void aRunThatDiedLeavesItsLinesToTheNextAndABacklogGoesOutInParts() {
        Account owner = Api.signup("Dee");
        long projectId = Api.createProject(owner, "DIED");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        String[] titles = {"1", "2", "3", "4", "5", "6", "7"};
        finishTasks(owner, projectId, titles);
        Instant now = Instant.now();
        QuarkusTransaction.requiringNew().run(() -> ChatMessage.update("claimedUntil = ?1, claimToken = 'gone' where channelId = ?2",
                now.plus(ChatDispatcher.CLAIM), id));
        assertThat(dispatcher.run()).isZero();
        TestClock.fix(now.plus(ChatDispatcher.CLAIM).plusSeconds(1));
        assertThat(dispatcher.run()).isEqualTo(ChatDispatcher.PER_CHANNEL);
        assertThat(dispatcher.run()).isEqualTo(titles.length - ChatDispatcher.PER_CHANNEL);
        assertThat(StubChat.linesAt(address)).hasSize(titles.length).doesNotHaveDuplicates();
    }
}
