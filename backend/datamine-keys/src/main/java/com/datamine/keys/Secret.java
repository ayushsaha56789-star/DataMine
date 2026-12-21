package com.datamine.keys;

import java.nio.charset.StandardCharsets;

/**
 * The secrets DataMine's services share: where each is configured, its entry in the key file, and what makes a value
 * unusable. DataMine 1.1 had a built-in development value for each, which anyone can read in its source code; those
 * values are refused, and so are values shorter than {@link #minLength}.
 */
public enum Secret {
    /** Signs the sign-in tokens (HMAC-SHA256): auth-service signs them, the gateway and the services check them. */
    JWT_SECRET(
            "The JWT secret",
            "DATAMINE_JWT_SECRET",
            "datamine.security.jwt-secret",
            "jwt-secret",
            32,
            48,
            "dev-only-jwt-secret-change-me-0123456789abcdef",
            "anyone who has it can make sign-in tokens of their own, with any permission"),
    /** Sent by the services to each other's internal endpoints. */
    INTERNAL_KEY(
            "The internal key",
            "DATAMINE_INTERNAL_KEY",
            "datamine.security.internal-key",
            "internal-key",
            16,
            32,
            "dev-only-internal-key-change-me",
            "anyone who has it can call the services' internal endpoints, which hand out saved passwords"),
    /** Encrypts saved database passwords, and webhook addresses and secrets (AES-256-GCM). */
    ENCRYPTION_KEY(
            "The encryption key",
            "DATAMINE_ENCRYPTION_KEY",
            "datamine.encryption.key",
            "encryption-key",
            16,
            32,
            "dev-only-encryption-key-change-me",
            "anyone who has it and a copy of DataMine's database can read the saved passwords");

    /** For messages: "The JWT secret". */
    public final String label;

    /** The environment variable; with {@code _FILE} appended, the variable that names a file holding the value. */
    public final String variable;

    /** The Spring property the applications read. */
    public final String property;

    /** The entry in the key file, and the name in {@code datamine.keys.needed}. */
    public final String fileEntry;

    /** The fewest characters (bytes in UTF-8) a value may have. */
    public final int minLength;

    /** Random bytes in a value DataMine makes (written in base64, so 4/3 as many characters). */
    public final int generatedBytes;

    /** DataMine 1.1's built-in development value. */
    public final String developmentValue;

    private final String risk;

    Secret(
            String label,
            String variable,
            String property,
            String fileEntry,
            int minLength,
            int generatedBytes,
            String developmentValue,
            String risk) {
        this.label = label;
        this.variable = variable;
        this.property = property;
        this.fileEntry = fileEntry;
        this.minLength = minLength;
        this.generatedBytes = generatedBytes;
        this.developmentValue = developmentValue;
        this.risk = risk;
    }

    /** The secret with this key-file entry name, or null. */
    public static Secret byEntry(String fileEntry) {
        for (Secret s : values()) {
            if (s.fileEntry.equals(fileEntry)) return s;
        }
        return null;
    }

    /**
     * Refuses a value that cannot be used.
     *
     * @param origin where the value came from (a variable, a file), for the message
     */
    void check(String value, String origin) {
        String v = value == null ? "" : value.trim();
        if (v.equals(developmentValue)) {
            throw new SecretException(
                    label + " from " + origin + " is DataMine 1.1's development value, which anyone can read in"
                            + " DataMine's source code: " + risk + ".",
                    "Remove it. With no value set, DataMine makes a random one at the next start and keeps it in its"
                            + " key file (datamine.keys in DATAMINE_DATA_DIR, or DATAMINE_KEY_FILE)" + movesValues()
                            + ". Or set a value of your own, for example from: openssl rand -base64 "
                            + generatedBytes);
        }
        if (v.getBytes(StandardCharsets.UTF_8).length < minLength) {
            throw new SecretException(
                    label + " from " + origin + " is too short: it needs at least " + minLength + " characters,"
                            + " because " + risk + ".",
                    "Set a longer value, for example from: openssl rand -base64 " + generatedBytes + ". Or remove it:"
                            + " with no value set, DataMine makes a random one and keeps it in its key file"
                            + movesValues() + ".");
        }
    }

    private String movesValues() {
        return this == ENCRYPTION_KEY
                ? ". Saved passwords and webhooks move to the new key by themselves: values saved with the"
                        + " development key can still be read for that"
                : "";
    }
}
