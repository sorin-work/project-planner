package com.projectplanner.chat;

import com.projectplanner.activity.ActivityEntry;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.StubChat;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class ChatChannelResourceTest {

    @Test
    void ownersAndManagersManageTheChannelsAndNobodyElse() {
        Account owner = Api.signup("Cora");
        Account manager = Api.signup("Cem");
        Account member = Api.signup("Cy");
        Account viewer = Api.signup("Cleo");
        Account stranger = Api.signup("Curt");
        Api.addMember(owner, manager, "MANAGER");
        Api.addMember(owner, member, "MEMBER");
        Api.addMember(owner, viewer, "CLIENT", Api.createClient(owner, "Acme"));
        String path = Chats.path(owner);
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);

        Map<String, Object> body = Chats.body("SLACK", Chats.slack(), null);
        Map.of(member, 403, viewer, 403, stranger, 404).forEach((who, status) -> {
            who.as().get(path).then().statusCode(status);
            who.as().body(body).post(path).then().statusCode(status);
            who.as().body(Map.of("active", false)).patch(path + "/" + id).then().statusCode(status);
            who.as().post(path + "/" + id + "/test").then().statusCode(status);
            who.as().delete(path + "/" + id).then().statusCode(status);
        });
        assertThat(StubChat.at(address)).isEmpty();

        // Somebody else's channel, by way of one's own organisation.
        String own = Chats.path(stranger) + "/" + id;
        stranger.as().body(Map.of("active", false)).patch(own).then().statusCode(404);
        stranger.as().post(own + "/test").then().statusCode(404);
        stranger.as().delete(own).then().statusCode(404);

        manager.as().get(path).then().statusCode(200).body("channels", hasSize(1)).body("channels[0].active", equalTo(true));
        manager.as().delete(path + "/" + id).then().statusCode(204);
        manager.as().get(path).then().statusCode(200).body("channels", hasSize(0));
        manager.as().delete(path + "/" + id).then().statusCode(404);
    }

    @Test
    void theAddressIsStoredEncryptedAndNeverGivenOut() {
        Account owner = Api.signup("Ada");
        String address = Chats.slack();
        String token = address.substring(address.lastIndexOf('/') + 1);
        String end = address.substring(address.length() - 4);
        long id = owner.as().body(Chats.body("SLACK", "  " + address + " ", null)).post(Chats.path(owner)).then().statusCode(201)
                .body("addressEnd", equalTo(end)).body("address", nullValue()).body(not(containsString(token)))
                .extract().jsonPath().getLong("id");
        owner.as().get(Chats.path(owner)).then().body(not(containsString(token))).body("kinds", contains("SLACK", "MATTERMOST", "DISCORD"));
        owner.as().body(Map.of("name", "#other")).patch(Chats.path(owner) + "/" + id).then().statusCode(200).body(not(containsString(token)));
        owner.as().post(Chats.path(owner) + "/" + id + "/test").then().statusCode(200).body(not(containsString(token)));

        QuarkusTransaction.requiringNew().run(() -> {
            ChatChannel channel = ChatChannel.findById(id);
            assertThat(channel.address).startsWith("v1.").doesNotContain("slack").doesNotContain(token);
            List<ActivityEntry> activity = ActivityEntry.list("organisationId = ?1 and action like 'chat.%' order by id", owner.orgId());
            assertThat(activity).extracting(a -> a.summary).containsExactly("Added the Slack channel #general", "Changed the Slack channel #other");
        });
    }

    @Test
    void anAddressThatIsNotOneIsRefusedWithoutBeingRepeated() {
        Account owner = Api.signup("Bea");
        String token = Chats.token();
        for (String bad : List.of("http://hooks.slack.com/services/T0/B0/" + token, "https://hooks.slack.com.evil.test/services/T0/B0/" + token,
                "https://me@hooks.slack.com/services/T0/B0/" + token, "https://hooks.slack.com:444/services/T0/B0/" + token)) {
            owner.as().body(Chats.body("SLACK", bad, null)).post(Chats.path(owner)).then().statusCode(400)
                    .body("code", equalTo("invalid_chat_address")).body(not(containsString(token)));
        }
        owner.as().body(Chats.body("MATTERMOST", "https://other.example.test/hooks/" + token, null)).post(Chats.path(owner))
                .then().statusCode(400).body("code", equalTo("invalid_chat_address"));
        owner.as().body(Chats.body("SLACK", "x".repeat(501) + token, null)).post(Chats.path(owner)).then().statusCode(400)
                .body("code", equalTo("validation_failed")).body(not(containsString(token)));

        long id = Chats.add(owner, "MATTERMOST", Chats.mattermost(), null);
        owner.as().body(Map.of("address", Chats.slack())).patch(Chats.path(owner) + "/" + id).then().statusCode(400)
                .body("code", equalTo("invalid_chat_address"));
        owner.as().body(Map.of("name", "  ")).patch(Chats.path(owner) + "/" + id).then().statusCode(400)
                .body("code", equalTo("chat_name_missing"));
    }

    @Test
    void moneyIsOnlyHeardAboutByAChannelThatAskedForIt() {
        Account owner = Api.signup("Mo");
        owner.as().body(Chats.body("SLACK", Chats.slack(), null)).post(Chats.path(owner)).then().statusCode(201)
                .body("events", contains("TASK_DONE", "MILESTONE_REACHED", "SCHEDULE", "HOURS_BUDGET", "TIMESHEET_SUBMITTED"));
        long projectId = Api.createProject(owner, "MNY");
        owner.as().body(Chats.body("SLACK", Chats.slack(), projectId)).post(Chats.path(owner)).then().statusCode(201)
                .body("projectId", equalTo((int) projectId)).body("projectName", equalTo("Project MNY"))
                .body("events", contains("TASK_DONE", "MILESTONE_REACHED", "SCHEDULE", "HOURS_BUDGET"));
        owner.as().body(Chats.body("SLACK", Chats.slack(), null, "MONEY_BUDGET")).post(Chats.path(owner)).then().statusCode(201)
                .body("events", contains("MONEY_BUDGET"));
        Map<String, Object> none = Chats.body("SLACK", Chats.slack(), null);
        none.put("events", List.of());
        owner.as().body(none).post(Chats.path(owner)).then().statusCode(400).body("code", equalTo("validation_failed"));
    }

    @Test
    void aChannelCanBelongToOneProjectOfItsOrganisation() {
        Account owner = Api.signup("Pia");
        Account stranger = Api.signup("Pit");
        long foreign = Api.createProject(stranger, "FOR");
        long projectId = Api.createProject(owner, "OWN");
        owner.as().body(Chats.body("SLACK", Chats.slack(), foreign)).post(Chats.path(owner)).then().statusCode(404);
        owner.as().body(Chats.body("SLACK", Chats.slack(), projectId, "TIMESHEET_SUBMITTED")).post(Chats.path(owner)).then().statusCode(400)
                .body("code", equalTo("week_without_project"));

        long id = Chats.add(owner, "SLACK", Chats.slack(), null);
        String path = Chats.path(owner) + "/" + id;
        owner.as().body(Map.of("projectId", foreign)).patch(path).then().statusCode(404);
        owner.as().body(Map.of("projectId", projectId)).patch(path).then().statusCode(400).body("code", equalTo("week_without_project"));
        owner.as().body(Map.of("projectId", projectId, "events", List.of("TASK_DONE"))).patch(path).then().statusCode(200)
                .body("projectId", equalTo((int) projectId)).body("events", contains("TASK_DONE"));
        owner.as().body(Map.of("clearProject", true)).patch(path).then().statusCode(200).body("projectId", nullValue());

        // A channel of a project goes with it, and does not turn into one for all of them.
        owner.as().body(Map.of("projectId", projectId)).patch(path).then().statusCode(200);
        owner.as().delete("/api/projects/" + projectId).then().statusCode(204);
        owner.as().get(Chats.path(owner)).then().body("channels", hasSize(0));
    }

    @Test
    void anOrganisationHasTwentyChannelsAtMost() {
        Account owner = Api.signup("Tia");
        for (int i = 0; i < ChatChannelService.MAX_CHANNELS; i++) {
            Chats.add(owner, "DISCORD", Chats.discord(), null);
        }
        owner.as().body(Chats.body("DISCORD", Chats.discord(), null)).post(Chats.path(owner)).then().statusCode(409)
                .body("code", equalTo("too_many_channels"));
    }

    @Test
    void aTestMessageSaysWhetherItArrived() {
        Account owner = Api.signup("Tess");
        for (Map.Entry<String, String> kind : Map.of("SLACK", Chats.slack(), "DISCORD", Chats.discord(), "MATTERMOST", Chats.mattermost()).entrySet()) {
            String address = kind.getValue();
            long id = Chats.add(owner, kind.getKey(), address, null);
            assertThat(StubChat.at(address)).as("nothing is sent by adding it").isEmpty();
            String path = Chats.path(owner) + "/" + id;
            owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(true))
                    .body("channel.lastSuccessAt", notNullValue()).body("channel.lastFailure", nullValue());
            assertThat(StubChat.at(address)).hasSize(1);
            assertThat(StubChat.at(address).getFirst().text()).startsWith("This is a test message from project-planner.")
                    .contains("http://planner.test/settings?org=" + owner.orgId());

            StubChat.answer(address, 500);
            owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(false))
                    .body("channel.lastFailure", equalTo("SERVER_ERROR")).body("channel.active", equalTo(true));

            StubChat.answer(address, new StubChat.Answer(429, "120", null));
            owner.as().post(path + "/test").then().statusCode(200).body("channel.lastFailure", equalTo("RATE_LIMITED"));
            int calls = StubChat.at(address).size();
            owner.as().post(path + "/test").then().statusCode(429).body("code", equalTo("chat_busy")).header("Retry-After", notNullValue());
            assertThat(StubChat.at(address)).as("the chat asked for a pause").hasSize(calls);

            // Saved again, it starts afresh. An address that is gone switches the channel off.
            StubChat.answer(address, 404);
            owner.as().body(Map.of("address", address)).patch(path).then().statusCode(200).body("lastFailure", nullValue());
            owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(false))
                    .body("channel.lastFailure", equalTo("REMOVED")).body("channel.active", equalTo(false));

            // Tested while it is off, and then switched on again.
            StubChat.answer(address, 200);
            owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(true))
                    .body("channel.active", equalTo(false)).body("channel.lastFailure", nullValue());
            owner.as().body(Map.of("active", true)).patch(path).then().statusCode(200).body("active", equalTo(true));
        }
    }

    @Test
    void aStoredAddressThatNoLongerOpensHasToBeEnteredAgain() {
        Account owner = Api.signup("Jo");
        long id = Chats.add(owner, "SLACK", Chats.slack(), null);
        String path = Chats.path(owner) + "/" + id;
        // As after a change of JWT_SECRET.
        QuarkusTransaction.requiringNew().run(() -> ChatChannel.update("address = 'v1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA' where id = ?1", id));
        owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(false))
                .body("channel.lastFailure", equalTo("UNREADABLE")).body("channel.active", equalTo(false));
        owner.as().body(Map.of("active", true)).patch(path).then().statusCode(409).body("code", equalTo("chat_address_needed"));
        owner.as().body(Map.of("active", true, "address", Chats.slack())).patch(path).then().statusCode(200)
                .body("active", equalTo(true)).body("lastFailure", nullValue());
        owner.as().post(path + "/test").then().statusCode(200).body("delivered", equalTo(true));
    }

    @Test
    void nothingIsLoggedThatNamesTheAddress() throws Exception {
        Account owner = Api.signup("Lou");
        String address = Chats.slack();
        String token = address.substring(address.lastIndexOf('/') + 1);
        List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                lines.add(record.getMessage() + java.util.Arrays.toString(record.getParameters()) + record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger root = Logger.getLogger("");
        root.addHandler(handler);
        try {
            long id = Chats.add(owner, "SLACK", address, null);
            for (int status : new int[] {200, 302, 400, 500, 404}) {
                StubChat.answer(address, status);
                owner.as().post(Chats.path(owner) + "/" + id + "/test").then().statusCode(200);
            }
            owner.as().body(Chats.body("SLACK", address + "?", null)).post(Chats.path(owner)).then().statusCode(400);
        } finally {
            root.removeHandler(handler);
        }
        assertThat(lines).noneMatch(line -> line.contains(token));
    }

    @Test
    void aSlowTestHoldsNothingUp() throws Exception {
        Account owner = Api.signup("Sol");
        String address = Chats.slack();
        long id = Chats.add(owner, "SLACK", address, null);
        String path = Chats.path(owner) + "/" + id;
        CountDownLatch answer = new CountDownLatch(1);
        StubChat.answer(address, new StubChat.Answer(200, null, answer));
        Thread waiting = Thread.ofVirtual().start(() -> owner.as().post(path + "/test"));
        try {
            StubChat.awaitCall(address);
            owner.as().body(Map.of("name", "#renamed")).patch(path).then().statusCode(200);
        } finally {
            answer.countDown();
            waiting.join(10_000);
        }
        owner.as().get(Chats.path(owner)).then().body("channels[0].name", equalTo("#renamed")).body("channels[0].lastSuccessAt", notNullValue());
    }
}
