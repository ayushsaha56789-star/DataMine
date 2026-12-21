package com.datamine.keys;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Who may read a service's metrics ({@code /actuator/prometheus}): whoever sends {@code Authorization: Bearer} with
 * the token in {@code DATAMINE_METRICS_TOKEN}, such as Prometheus. Without a token the metrics are not served at all
 * (the counters are still kept); a token shorter than {@value #MIN_LENGTH} characters stops the start.
 *
 * <p>The metrics hold no secret, but they tell how DataMine is used (sign-in failures, migrations, the API's paths),
 * and the services also listen on the network when started with the scripts.
 */
public final class MetricsToken {

    /** The environment variable. */
    public static final String VARIABLE = "DATAMINE_METRICS_TOKEN";

    /** The Spring property the services read it from. */
    public static final String PROPERTY = "datamine.metrics.token";

    /** Where the metrics are served. */
    public static final String PATH = "/actuator/prometheus";

    static final int MIN_LENGTH = 16;

    private static final String BEARER = "Bearer ";

    private final byte[] token;

    private MetricsToken(byte[] token) {
        this.token = token;
    }

    /**
     * @param value the configured token; empty or null for none
     * @throws SecretException when it is too short
     */
    public static MetricsToken of(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return new MetricsToken(null);
        byte[] bytes = v.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_LENGTH) {
            throw new SecretException(
                    "The metrics token (" + VARIABLE + ") is too short: it needs at least " + MIN_LENGTH
                            + " characters, because whoever has it can read how DataMine is used.",
                    "Set a longer value, for example from: openssl rand -hex 32. Or remove it: without it the metrics"
                            + " are not served.");
        }
        return new MetricsToken(bytes);
    }

    /** Whether a token is set, and so the metrics are served. */
    public boolean configured() {
        return token != null;
    }

    /** Whether this {@code Authorization} header carries the token. Never true without a token set. */
    public boolean accepts(String authorization) {
        if (token == null || authorization == null) return false;
        if (authorization.length() <= BEARER.length() || !authorization.regionMatches(true, 0, BEARER, 0, 7)) {
            return false;
        }
        byte[] sent = authorization.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(sent, token);
    }

    /** The answer to a request without the token, when one is set. */
    public static String refusal() {
        return "The metrics need the metrics token: Authorization: Bearer <" + VARIABLE + ">";
    }

    /** The answer when no token is set. */
    public static String off() {
        return "The metrics are not served: start DataMine with " + VARIABLE + " set (docs/SETUP.md, Observability)";
    }
}
