package com.datamine.migration.domain;

/** Who started a run: a person (start, or the first run of "create and start") or the migration's schedule. */
public enum RunTrigger {
    MANUAL,
    SCHEDULE
}
