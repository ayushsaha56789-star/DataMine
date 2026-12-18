package com.datamine.migration.domain;

/**
 * How a table was compared: row by row, matched on the primary key ({@code KEYS}), or, for a table without one, by
 * its number of rows only ({@code COUNT}).
 */
public enum CompareMethod {
    KEYS,
    COUNT
}
