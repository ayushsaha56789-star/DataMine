package com.datamine.auth.web;

import com.datamine.auth.config.AuthProperties;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * The cookie that holds a session's refresh token: {@code HttpOnly} (no script reads it), {@code SameSite=Strict}
 * (no other site's page sends it), sent only to {@code /api/auth}, and {@code Secure} over HTTPS.
 */
@Component
public class RefreshCookie {

    public static final String NAME = "datamine_session";
    public static final String PATH = "/api/auth";

    private final AuthProperties properties;

    public RefreshCookie(AuthProperties properties) {
        this.properties = properties;
    }

    public String set(String refreshToken, Duration maxAge, ClientInfo client) {
        return build(refreshToken, maxAge, client);
    }

    /** Removes the cookie from the browser. */
    public String clear(ClientInfo client) {
        return build("", Duration.ZERO, client);
    }

    private String build(String value, Duration maxAge, ClientInfo client) {
        boolean secure = switch (properties.cookieSecure()) {
            case ALWAYS -> true;
            case NEVER -> false;
            case AUTO -> client.secure();
        };
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(PATH)
                .maxAge(maxAge.isNegative() ? Duration.ZERO : maxAge)
                .build()
                .toString();
    }
}
