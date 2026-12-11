package com.datamine.schema.domain;

/**
 * Which part of a plan to apply. Migrations create tables first and add foreign keys after the data is loaded, so
 * rows can be copied in any order.
 */
public enum ApplyPhase {
    ALL,
    TABLES,
    FOREIGN_KEYS
}
