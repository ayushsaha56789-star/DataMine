package com.datamine.dialect.sync;

/** What to do with a table that already exists on the target and differs from the source. */
public enum ExistingTableStrategy {
    /** Leave it alone. */
    SKIP,
    /** Add the columns it is missing; nothing is dropped or changed (the default). */
    ALTER_ADD_COLUMNS,
    /** Drop it and create it again: its rows are deleted, so applying it needs an explicit confirmation. */
    DROP_AND_CREATE
}
