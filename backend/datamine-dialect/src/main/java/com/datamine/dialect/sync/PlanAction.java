package com.datamine.dialect.sync;

/** What applying the plan does to a table. */
public enum PlanAction {
    CREATE,
    ALTER,
    RECREATE,
    SKIP,
    NONE
}
