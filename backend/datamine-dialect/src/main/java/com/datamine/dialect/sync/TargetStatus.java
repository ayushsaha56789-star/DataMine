package com.datamine.dialect.sync;

/** How the target table compares with the source table. */
public enum TargetStatus {
    MISSING,
    EXISTS_MATCH,
    EXISTS_DIFF
}
