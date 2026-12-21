package com.datamine.common.security;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Claim names and signing key shared by the token issuer (auth-service) and every token consumer. */
public final class JwtClaims {

    /** Numeric user id. */
    public static final String USER_ID = "uid";
    /** Display name. */
    public static final String FULL_NAME = "name";
    /** Role names. */
    public static final String ROLES = "roles";
    /** Permission codes, mapped 1:1 to Spring Security authorities. */
    public static final String PERMISSIONS = "perms";
    /**
     * Set on tokens a DataMine service got for a user (a scheduled run starts as the schedule's owner), with what
     * they are for. Such tokens last a minute and are accepted only by internal endpoints: the gateway and the
     * public endpoints of every service refuse them.
     */
    public static final String RUN_AS = "run_as";
    /**
     * The sign-in session a token belongs to (auth-service's {@code user_session}). The gateway refuses a token whose
     * session has ended; tokens without one (DataMine 1.1's, a service's run-as tokens) never pass the gateway.
     */
    public static final String SESSION_ID = "sid";
    /**
     * The user's token version when the token was made. Changes that must reach tokens already issued (roles,
     * permissions, password, disabling) raise the version, and the gateway refuses tokens with an older one.
     */
    public static final String TOKEN_VERSION = "ver";
    /**
     * Set while the user's password is one someone else chose (an administrator, or the built-in default). Such a
     * token works only for changing it ({@link #PASSWORD_CHANGE_PATHS}); every other request is refused.
     */
    public static final String MUST_CHANGE_PASSWORD = "chpw";

    /** What a token with {@link #MUST_CHANGE_PASSWORD} may do: who am I, change the password, sign out. */
    public static final List<String> PASSWORD_CHANGE_PATHS =
            List.of("GET /api/auth/me", "POST /api/auth/change-password", "POST /api/auth/logout");

    /** HS256 needs a key of at least 256 bits. */
    public static final int MIN_SECRET_BYTES = 32;

    private JwtClaims() {}

    public static SecretKey signingKey(String secret) {
        byte[] bytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("datamine.security.jwt-secret (DATAMINE_JWT_SECRET) must be at least "
                    + MIN_SECRET_BYTES + " bytes long");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
}
