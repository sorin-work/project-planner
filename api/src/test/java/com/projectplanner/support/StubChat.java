package com.projectplanner.support;

import com.projectplanner.chat.ChatSender;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.Mock;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Stands in for every chat in the tests. The sender is the real one, with its client and
 * its timeouts, except that each request goes to a server on this machine instead of the
 * host in the address. The checks of the address run as they do for real, and no test can
 * reach Slack, Mattermost or Discord even by mistake.
 */
@Mock
@Singleton
public class StubChat extends ChatSender {

    /** What arrived: the address that was called, and the JSON. */
    public record Received(String address, JsonPath json) {
        /** The text, whichever field this kind of chat has it in. */
        public String text() {
            String text = json.getString("text");
            return text != null ? text : json.getString("content");
        }

        public String firstLine() {
            return text().lines().findFirst().orElse("");
        }
    }

    /** What an address answers with, instead of 200. A latch holds the answer back until it is opened. */
    public record Answer(int status, String retryAfter, CountDownLatch hold) {
    }

    private static final List<Received> RECEIVED = new CopyOnWriteArrayList<>();
    private static final Map<String, Answer> ANSWERS = new ConcurrentHashMap<>();
    private static final HttpServer SERVER = start();

    public StubChat() {
        super(Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    @Override
    protected URI wire(URI address) {
        return URI.create("http://127.0.0.1:" + SERVER.getAddress().getPort() + "/" + address.getAuthority() + address.getRawPath());
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "stub-chat");
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/", exchange -> {
                String address = "https:/" + exchange.getRequestURI();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                RECEIVED.add(new Received(address, new JsonPath(body)));
                Answer answer = ANSWERS.getOrDefault(address, new Answer(200, null, null));
                if (answer.hold() != null) {
                    try {
                        answer.hold().await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (answer.retryAfter() != null) {
                    exchange.getResponseHeaders().add("Retry-After", answer.retryAfter());
                }
                exchange.sendResponseHeaders(answer.status(), -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void answer(String address, int status) {
        ANSWERS.put(address, new Answer(status, null, null));
    }

    public static void answer(String address, Answer answer) {
        ANSWERS.put(address, answer);
    }

    /** What arrived at one address, oldest first. */
    public static List<Received> at(String address) {
        return RECEIVED.stream().filter(r -> r.address().equals(address)).toList();
    }

    /** Waits until something arrived at the address, answered or not. */
    public static void awaitCall(String address) throws InterruptedException {
        for (int i = 0; i < 500 && at(address).isEmpty(); i++) {
            Thread.sleep(20);
        }
        if (at(address).isEmpty()) {
            throw new AssertionError("Nothing was sent to the address");
        }
    }

    /** The first lines of what arrived at one address: the messages without their links. */
    public static List<String> linesAt(String address) {
        return at(address).stream().map(Received::firstLine).toList();
    }
}
