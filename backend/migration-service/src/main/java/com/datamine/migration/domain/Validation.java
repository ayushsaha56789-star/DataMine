package com.datamine.migration.domain;

/** Row-count check after a table is copied: the target holds exactly the rows written. */
public enum Validation {
    MATCH,
    MISMATCH
}
