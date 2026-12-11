package com.datamine.migration.domain;

/** Where one table of a migration is. */
public enum TableStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    STOPPED,
    SKIPPED
}
