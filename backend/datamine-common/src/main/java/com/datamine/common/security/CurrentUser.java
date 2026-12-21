package com.datamine.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Optional;

/** The signed-in user of the current request, read from the verified JWT. */
public final class CurrentUser {

    /** Name recorded when no user is signed in (background work, internal calls). */
    public static final String SYSTEM = "system";

    private CurrentUser() {}

    public static Optional<Jwt> jwt() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken token) return Optional.of(token.getToken());
        return Optional.empty();
    }

    /** The raw bearer token, used to call other services on the user's behalf. */
    public static Optional<String> token() {
        return jwt().map(Jwt::getTokenValue);
    }

    public static String username() {
        return jwt().map(Jwt::getSubject).orElse(SYSTEM);
    }

    public static Optional<Long> userId() {
        return jwt().map(j -> j.getClaim(JwtClaims.USER_ID)).map(v -> ((Number) v).longValue());
    }

    /** The sign-in session of the current request's token, if it has one. */
    public static Optional<String> sessionId() {
        return jwt().map(j -> j.getClaimAsString(JwtClaims.SESSION_ID));
    }

    public static boolean has(Permission permission) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return false;
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if (permission.name().equals(authority.getAuthority())) return true;
        }
        return false;
    }
}
