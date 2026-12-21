package com.datamine.common.web;

import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A failure with a message that is safe to show to the user. Rendered as an RFC 7807 problem detail. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final Map<String, String> errors;
    private final Duration retryAfter;

    public ApiException(HttpStatus status, String message) {
        this(status, message, Map.of(), null);
    }

    private ApiException(HttpStatus status, String message, Map<String, String> errors, Duration retryAfter) {
        super(message);
        this.status = status;
        this.errors = errors;
        this.retryAfter = retryAfter;
    }

    public HttpStatus status() {
        return status;
    }

    /** Field name to message, for validation failures found in code (rendered like annotation failures). */
    public Map<String, String> errors() {
        return errors;
    }

    /** How long the client should wait before trying again ({@code Retry-After}); null when it does not matter. */
    public Duration retryAfter() {
        return retryAfter;
    }

    /** 400 with {@code errors: {field: message}}, for rules that span several fields. */
    public static ApiException invalid(Map<String, String> errors) {
        if (errors == null || errors.isEmpty()) throw new IllegalArgumentException("errors must not be empty");
        Map<String, String> ordered = Collections.unmodifiableMap(new LinkedHashMap<>(errors));
        Map.Entry<String, String> first = ordered.entrySet().iterator().next();
        return new ApiException(HttpStatus.BAD_REQUEST, first.getKey() + ": " + first.getValue(), ordered, null);
    }

    /** 429 with {@code Retry-After}: the client tried too often and should wait. */
    public static ApiException tooManyRequests(String message, Duration retryAfter) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, message, Map.of(), retryAfter);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, message);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, message);
    }

    public static ApiException notFound(String what, Object id) {
        return new ApiException(HttpStatus.NOT_FOUND, what + " " + id + " was not found");
    }

    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, message);
    }
}
