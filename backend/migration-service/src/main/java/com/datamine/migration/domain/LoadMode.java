package com.datamine.migration.domain;

/** APPEND keeps the rows already in the target table; TRUNCATE_INSERT empties it first. */
public enum LoadMode {
    APPEND,
    TRUNCATE_INSERT
}
