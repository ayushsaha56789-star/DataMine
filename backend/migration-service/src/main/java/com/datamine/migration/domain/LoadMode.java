package com.datamine.migration.domain;

/**
 * APPEND keeps the rows already in the target table; TRUNCATE_INSERT empties it first; UPSERT updates the rows whose
 * primary key is already on the target and inserts the others.
 */
public enum LoadMode {
    APPEND,
    TRUNCATE_INSERT,
    UPSERT
}
