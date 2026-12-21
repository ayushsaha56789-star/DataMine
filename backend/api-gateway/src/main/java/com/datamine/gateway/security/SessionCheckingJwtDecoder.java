package com.datamine.gateway.security;

import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;

/**
 * A sign-in token passes when its signature, issuer and expiry are right (the decoder it wraps) and its session is
 * still on, at its user's current token version ({@link SessionCheck}). Tokens without a session, such as those of
 * DataMine 1.1, do not pass: their users sign in again.
 */
public class SessionCheckingJwtDecoder implements ReactiveJwtDecoder {

    /** The claims auth-service puts in every sign-in token (datamine-common's JwtClaims). */
    static final String SESSION_ID = "sid";

    static final String TOKEN_VERSION = "ver";

    private final ReactiveJwtDecoder tokens;
    private final SessionCheck sessions;

    public SessionCheckingJwtDecoder(ReactiveJwtDecoder tokens, SessionCheck sessions) {
        this.tokens = tokens;
        this.sessions = sessions;
    }

    @Override
    public Mono<Jwt> decode(String token) {
        return tokens.decode(token).flatMap(jwt -> {
            String sessionId = jwt.getClaimAsString(SESSION_ID);
            Object version = jwt.getClaims().get(TOKEN_VERSION);
            if (sessionId == null || sessionId.isBlank() || !(version instanceof Number number)) {
                return Mono.error(new BadJwtException("This token belongs to no session: sign in again"));
            }
            return sessions.check(sessionId, number.intValue()).thenReturn(jwt);
        });
    }
}
