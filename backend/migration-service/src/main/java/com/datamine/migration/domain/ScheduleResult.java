package com.datamine.migration.domain;

/** What happened the last time a schedule came due. */
public enum ScheduleResult {
    STARTED,
    /** The previous run was still going. */
    SKIPPED,
    /** The run could not begin; the schedule's message says why. */
    NOT_STARTED
}
