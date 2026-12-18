package com.datamine.migration.domain;

/**
 * State of a data compare, and of each of its tables. {@code PENDING} is a table not reached yet; {@code EQUAL} and
 * {@code DIFFERENT} are the results; {@code FAILED} means a table (or the compare) could not be compared.
 */
public enum CompareStatus {
    PENDING,
    RUNNING,
    EQUAL,
    DIFFERENT,
    FAILED,
    STOPPED;

    public boolean isFinished() {
        return this != PENDING && this != RUNNING;
    }
}
