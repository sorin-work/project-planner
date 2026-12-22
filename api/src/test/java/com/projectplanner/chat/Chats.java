package com.projectplanner.chat;

import com.projectplanner.support.Api.Account;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Addresses and channels for the chat tests. Every address is made up and used by one test. */
final class Chats {

    private Chats() {
    }

    static String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static String slack() {
        return "https://hooks.slack.com/services/T0TEST/B0TEST/" + token();
    }

    static String discord() {
        return "https://discord.com/api/webhooks/123456789/" + token();
    }

    static String mattermost() {
        return "https://chat.example.test/hooks/" + token();
    }

    static String path(Account who) {
        return "/api/orgs/" + who.orgId() + "/chat-channels";
    }

    static Map<String, Object> body(String kind, String address, Long projectId, String... events) {
        Map<String, Object> body = new HashMap<>(Map.of("kind", kind, "name", "#general", "address", address));
        if (projectId != null) {
            body.put("projectId", projectId);
        }
        if (events.length > 0) {
            body.put("events", List.of(events));
        }
        return body;
    }

    static long add(Account owner, String kind, String address, Long projectId, String... events) {
        Number id = owner.as().body(body(kind, address, projectId, events)).post(path(owner))
                .then().statusCode(201).extract().path("id");
        return id.longValue();
    }
}
