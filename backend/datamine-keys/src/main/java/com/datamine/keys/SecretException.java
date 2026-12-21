package com.datamine.keys;

/**
 * A secret DataMine cannot use (a development value, too short) or cannot read or make. The service does not start;
 * {@link SecretFailureAnalyzer} prints the message and what to do.
 */
public class SecretException extends RuntimeException {

    private final String action;

    SecretException(String description, String action) {
        this(description, action, null);
    }

    SecretException(String description, String action, Throwable cause) {
        super(description, cause);
        this.action = action;
    }

    /** What to do about it. */
    public String getAction() {
        return action;
    }
}
