package com.projectplanner.common;

import java.time.Duration;

/**
 * A business error with an HTTP status and a stable machine-readable code.
 * Mapped to an {@link ApiError} body by {@link ErrorMappers}.
 */
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;
    private Duration retryAfter;
    private String challenge;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    /** How long the client should wait before it tries again, sent as {@code Retry-After}. Null when it says nothing. */
    public Duration retryAfter() {
        return retryAfter;
    }

    /** Sends {@code Retry-After} with the answer, in whole seconds, rounded up. */
    public ApiException retryAfter(Duration wait) {
        this.retryAfter = wait;
        return this;
    }

    /** What the client has to send with the code from an authenticator app. Null for every other error. */
    public String challenge() {
        return challenge;
    }

    /** Sends {@link ApiError#challenge()} with the answer. */
    public ApiException challenge(String challenge) {
        this.challenge = challenge;
        return this;
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(401, "unauthorized", message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(403, "forbidden", message);
    }

    /** A read only API token sent something other than a read. */
    public static ApiException readOnlyToken() {
        return new ApiException(403, "read_only_token", "This API token can only read");
    }

    /** An API token at an endpoint that is about the account itself. */
    public static ApiException tokenNotAllowed() {
        return new ApiException(403, "token_not_allowed", "An API token can't do this. Sign in with your password.");
    }

    public static ApiException notFound(String what) {
        return new ApiException(404, "not_found", what + " not found");
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }
}
