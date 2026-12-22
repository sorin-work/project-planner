package com.projectplanner.chat;

import com.projectplanner.chat.ChatSender.Result;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The call itself, against a server on this machine. */
class ChatSenderTest {

    private static final URI ADDRESS = URI.create("https://hooks.slack.com/services/x");

    private HttpServer server;
    private ExecutorService threads;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private volatile int port;

    @BeforeEach
    void start() throws IOException {
        threads = Executors.newCachedThreadPool();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        threads.shutdownNow();
    }

    private final ChatSender sender = new ChatSender(Duration.ofSeconds(1), Duration.ofSeconds(1)) {
        @Override
        protected URI wire(URI address) {
            return URI.create("http://127.0.0.1:" + port + address.getPath());
        }
    };

    private void answer(int status, Map<String, String> headers) {
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            bodies.add(exchange.getRequestHeaders().getFirst("Content-Type") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            headers.forEach(exchange.getResponseHeaders()::add);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
    }

    private Result send() {
        return sender.send(ADDRESS, Map.of("text", "Grüße"));
    }

    @Test
    void postsJson() {
        answer(200, Map.of());
        assertThat(send()).isEqualTo(Result.DELIVERED);
        assertThat(bodies).containsExactly("application/json; charset=utf-8 {\"text\":\"Grüße\"}");
    }

    @Test
    void followsNoRedirect() {
        answer(302, Map.of("Location", "http://127.0.0.1:" + port + "/elsewhere"));
        assertThat(send().failure()).isEqualTo(ChatFailure.REFUSED);
        assertThat(paths).containsExactly("/services/x");
    }

    @Test
    void doesNotWaitForAnAnswerThatDoesNotCome() {
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        long started = System.nanoTime();
        assertThat(send().failure()).isEqualTo(ChatFailure.UNREACHABLE);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void doesNotReadAnAnswerWithoutAnEnd() {
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 100_000; i++) {
                    out.write(chunk);
                }
            }
        });
        long started = System.nanoTime();
        assertThat(send()).isEqualTo(Result.DELIVERED);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void nobodyThereIsAFailureLikeAnyOther() throws IOException {
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        assertThat(send().failure()).isEqualTo(ChatFailure.UNREACHABLE);
    }

    @Test
    void onlyCallsHttps() {
        assertThatThrownBy(() -> sender.send(URI.create("http://hooks.slack.com/services/x"), Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ChatSender().wire(ADDRESS)).as("outside the tests the address is the one that is called").isEqualTo(ADDRESS);
    }

    @Test
    void theStatusSaysWhatCameOfIt() {
        assertThat(ChatSender.result(204, null)).isEqualTo(Result.DELIVERED);
        for (int status : new int[] {401, 404, 410}) {
            assertThat(ChatSender.result(status, null).failure()).as("%d", status).isEqualTo(ChatFailure.REMOVED);
        }
        for (int status : new int[] {301, 307, 400, 403, 413}) {
            assertThat(ChatSender.result(status, null).failure()).as("%d", status).isEqualTo(ChatFailure.REFUSED);
        }
        for (int status : new int[] {408, 500, 502, 503}) {
            assertThat(ChatSender.result(status, null).failure()).as("%d", status).isEqualTo(ChatFailure.SERVER_ERROR);
        }
        assertThat(ChatSender.result(429, "30")).isEqualTo(new Result(ChatFailure.RATE_LIMITED, Duration.ofSeconds(30)));
    }

    @Test
    void retryAfterIsReadInSecondsAndKeptWithinReason() {
        assertThat(ChatSender.pause("30")).isEqualTo(Duration.ofSeconds(30));
        assertThat(ChatSender.pause("64.57")).isEqualTo(Duration.ofSeconds(65));
        assertThat(ChatSender.pause("0")).isEqualTo(Duration.ofSeconds(1));
        assertThat(ChatSender.pause("999999999")).isEqualTo(ChatSender.LONGEST_PAUSE);
        for (String odd : new String[] {null, "", "-5", "NaN", "1e9", "Wed, 21 Oct 2026 07:28:00 GMT", "99999999999999999999"}) {
            assertThat(ChatSender.pause(odd)).as(odd).isEqualTo(ChatSender.DEFAULT_PAUSE);
        }
    }
}
