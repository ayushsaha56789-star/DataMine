package com.datamine.migration.domain;

/**
 * How a run in the history ended. {@code SKIPPED} and {@code NOT_STARTED} are times a schedule came due without a
 * run: the previous run was still going, or the run could not begin (the reason is in the message).
 */
public enum RunOutcome {
    RUNNING,
    COMPLETED,
    COMPLETED_WITH_WARNINGS,
    FAILED,
    STOPPED,
    SKIPPED,
    NOT_STARTED;

    public static RunOutcome of(MigrationStatus status) {
        return switch (status) {
            case COMPLETED -> COMPLETED;
            case COMPLETED_WITH_WARNINGS -> COMPLETED_WITH_WARNINGS;
            case STOPPED -> STOPPED;
            case FAILED -> FAILED;
            default -> RUNNING;
        };
    }
}
