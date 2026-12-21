package com.datamine.gateway.security;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * Whether the sign-in session a token belongs to is still on, and which token version its user is at, as auth-service
 * says ({@code GET /internal/auth/sessions/{id}}).
 *
 * <p>An answer is kept for {@code datamine.gateway.session-check} (30 seconds), so a session that ends, and a token
 * made too old by a change to its user (roles, password, a role's permissions), stop working within that time; every
 * request for the same session in that time uses the same answer, and requests that come while it is on its way wait
 * for it. A token newer than the kept answer (its user changed, and it was renewed since) makes the gateway ask again
 * at once.
 *
 * <p>When auth-service does not answer, no token is trusted: the request fails with 503 and says so.
 */
public class SessionCheck {

    private static final Logger log = LoggerFactory.getLogger(SessionCheck.class);

    /** Sent by DataMine's services to each other's {@code /internal/**} endpoints. */
    static final String INTERNAL_KEY_HEADER = "X-Internal-Key";

    static final String UNAVAILABLE =
            "auth-service is not running or not registered yet, so sign-ins cannot be checked. Start it, wait a few"
                    + " seconds and try again.";

    static final String OTHER_KEY = "auth-service refused the gateway's internal key, so sign-ins cannot be checked."
            + " The gateway and the services must read the same secrets: the same DATAMINE_INTERNAL_KEY, or the same"
            + " key file (DATAMINE_KEY_FILE or DATAMINE_DATA_DIR). Then restart the gateway.";

    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    /** What auth-service said about a session: on (with its user's token version) or ended. */
    record Status(boolean on, int tokenVersion) {
        static final Status ENDED = new Status(false, 0);
    }

    /** auth-service's answer. */
    record SessionStatus(String sessionId, long userId, int tokenVersion) {}

    private final WebClient http;
    private final Supplier<Mono<URI>> authService;
    private final String internalKey;
    private final AsyncCache<String, Status> statuses;

    /**
     * @param http        the client to ask with
     * @param authService the address of an auth-service instance (empty when none is registered)
     * @param internalKey the services' internal key
     * @param keep        how long an answer is kept
     */
    public SessionCheck(WebClient http, Supplier<Mono<URI>> authService, String internalKey, Duration keep) {
        if (internalKey == null || internalKey.isBlank()) {
            throw new IllegalStateException(
                    "datamine.security.internal-key (DATAMINE_INTERNAL_KEY) is needed to ask auth-service about"
                            + " sessions");
        }
        this.http = http;
        this.authService = authService;
        this.internalKey = internalKey;
        this.statuses = Caffeine.newBuilder()
                .expireAfterWrite(keep)
                .maximumSize(100_000)
                .buildAsync();
    }

    /**
     * Completes empty when a token of this session and version may be used, with a {@link BadJwtException} when it may
     * not (the session ended, or the token is older than its user's last change), and with a 503 when auth-service
     * cannot say.
     */
    public Mono<Void> check(String sessionId, int tokenVersion) {
        return status(sessionId)
                .flatMap(status -> {
                    if (status.on() && tokenVersion > status.tokenVersion()) {
                        statuses.synchronous().invalidate(sessionId);
                        return status(sessionId);
                    }
                    return Mono.just(status);
                })
                .flatMap(status -> {
                    if (!status.on()) return Mono.error(new BadJwtException("The session of this token has ended"));
                    if (tokenVersion != status.tokenVersion()) {
                        return Mono.error(
                                new BadJwtException("This token was made before a change to its user: renew it"));
                    }
                    return Mono.empty();
                });
    }

    private Mono<Status> status(String sessionId) {
        // a request that is cancelled does not cancel the answer the others wait for
        return Mono.fromFuture(() -> statuses.get(sessionId, (id, executor) -> ask(id).toFuture()), true);
    }

    private Mono<Status> ask(String sessionId) {
        return authService
                .get()
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("no instance of auth-service is registered")))
                .flatMap(address -> http.get()
                        .uri(address + "/internal/auth/sessions/{id}", sessionId)
                        .header(INTERNAL_KEY_HEADER, internalKey)
                        .exchangeToMono(SessionCheck::read))
                .timeout(TIMEOUT)
                .onErrorMap(ex -> !(ex instanceof OtherKeyException), ex -> {
                    // logged, not kept as the cause: the error handler would take a refused connection for the
                    // routed service's
                    log.warn("Could not ask auth-service about a session: {}", ex.toString());
                    return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
                })
                .onErrorMap(OtherKeyException.class, ex -> {
                    log.error(OTHER_KEY);
                    return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, OTHER_KEY);
                });
    }

    /** auth-service does not know the gateway's internal key: a setup problem, not an outage. */
    private static final class OtherKeyException extends RuntimeException {
        OtherKeyException() {
            super("auth-service refused the internal key", null, false, false);
        }
    }

    private static Mono<Status> read(ClientResponse response) {
        if (response.statusCode().value() == HttpStatus.NOT_FOUND.value()) {
            return response.releaseBody().thenReturn(Status.ENDED);
        }
        if (response.statusCode().is2xxSuccessful()) {
            return response.bodyToMono(SessionStatus.class).map(s -> new Status(true, s.tokenVersion()));
        }
        if (response.statusCode().value() == HttpStatus.FORBIDDEN.value()) {
            return response.releaseBody().then(Mono.error(new OtherKeyException()));
        }
        return response.releaseBody()
                .then(Mono.error(new IllegalStateException(
                        "auth-service answered " + response.statusCode().value())));
    }
}
