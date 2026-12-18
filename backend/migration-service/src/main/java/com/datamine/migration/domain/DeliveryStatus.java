package com.datamine.migration.domain;

/** Where a webhook message stands. */
public enum DeliveryStatus {
    /** Waiting for its first attempt. */
    PENDING,
    /** An attempt failed; another one is due at {@code nextAttemptAt}. */
    RETRYING,
    DELIVERED,
    /** Given up: a permanent error, or every attempt failed. */
    FAILED
}
