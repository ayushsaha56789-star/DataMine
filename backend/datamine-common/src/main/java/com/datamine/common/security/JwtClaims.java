package com.datamine.common.security;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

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
