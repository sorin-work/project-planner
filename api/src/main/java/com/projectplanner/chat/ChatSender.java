package com.projectplanner.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The call to a chat. It takes an address that {@link ChatAddresses} has checked, follows no
 * redirect (which could lead anywhere), waits a few seconds and not longer, and goes by the
 * status alone: the body of the answer is never read, so it can be neither too long nor
 * repeated to anybody. Nothing is logged here, since the address is as good as a password
 * and the exceptions of an HTTP client like to name it.
 */
@Singleton
public class ChatSender {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(10);
    static final Duration DEFAULT_PAUSE = Duration.ofMinutes(1);
    static final Duration LONGEST_PAUSE = Duration.ofDays(1);
    /** Whole seconds, or with a fraction as Discord sends them. */
    private static final Pattern SECONDS = Pattern.compile("[0-9]{1,9}(\\.[0-9]{1,9})?");

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http;
    private final Duration answerTimeout;

    /** What came of a message: delivered when there is no failure. {@code pause} is only there when the chat asked for one. */
    public record Result(ChatFailure failure, Duration pause) {

        static final Result DELIVERED = new Result(null, null);

        static Result failed(ChatFailure failure) {
            return new Result(failure, null);
        }

        boolean delivered() {
            return failure == null;
        }
    }

    @Inject
    public ChatSender() {
        this(CONNECT_TIMEOUT, ANSWER_TIMEOUT);
    }

    protected ChatSender(Duration connectTimeout, Duration answerTimeout) {
        this.answerTimeout = answerTimeout;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
    }

    public Result send(URI address, Map<String, Object> payload) {
        if (!"https".equals(address.getScheme())) {
            throw new IllegalArgumentException("Only https");
        }
        HttpRequest request = HttpRequest.newBuilder(wire(address))
                .timeout(answerTimeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "project-planner")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes(payload)))
                .build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            // Closed unread, which drops the connection when there is more to come.
            response.body().close();
            return result(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null));
        } catch (IOException | RuntimeException e) {
            // Whatever the client throws is an outcome too: one odd channel must not end the round of the others.
            return Result.failed(ChatFailure.UNREACHABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed(ChatFailure.UNREACHABLE);
        }
    }

    /** Where the request really goes. The tests put a server of their own here, so that nothing reaches a real chat. */
    protected URI wire(URI address) {
        return address;
    }

    static Result result(int status, String retryAfter) {
        if (status >= 200 && status < 300) {
            return Result.DELIVERED;
        }
        return switch (status) {
            // 401 is Discord's answer to a token it does not know, 410 Slack's to an archived channel.
            case 401, 404, 410 -> Result.failed(ChatFailure.REMOVED);
            case 429 -> new Result(ChatFailure.RATE_LIMITED, pause(retryAfter));
            case 408 -> Result.failed(ChatFailure.SERVER_ERROR);
            default -> Result.failed(status >= 500 ? ChatFailure.SERVER_ERROR : ChatFailure.REFUSED);
        };
    }

    /** Rounded up to the second, at least one and at most a day. */
    static Duration pause(String retryAfter) {
        if (retryAfter == null || !SECONDS.matcher(retryAfter.trim()).matches()) {
            return DEFAULT_PAUSE;
        }
        Duration pause = Duration.ofSeconds(Math.max(1, (long) Math.ceil(Double.parseDouble(retryAfter.trim()))));
        return pause.compareTo(LONGEST_PAUSE) > 0 ? LONGEST_PAUSE : pause;
    }

    private byte[] bytes(Map<String, Object> payload) {
        try {
            return json.writeValueAsBytes(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The message is not JSON");
        }
    }
}
