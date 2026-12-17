package com.datamine.migration.domain;

/** How a schedule is written: one of the presets, or a cron rule. */
public enum ScheduleKind {
    /** Every N hours (1, 2, 3, 4, 6, 8 or 12), at a minute past the hour, counted from midnight. */
    HOURLY,
    DAILY,
    /** Monday to Friday. */
    WEEKDAYS,
    /** On chosen days of the week. */
    WEEKLY,
    /** On a day of the month (1 to 28), or on its last day. */
    MONTHLY,
    CRON
}
