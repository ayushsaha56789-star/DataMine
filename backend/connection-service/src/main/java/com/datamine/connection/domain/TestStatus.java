package com.datamine.connection.domain;

/** Outcome of the last test of a saved connection; {@code null} on a profile means never tested. */
public enum TestStatus {
    SUCCESS,
    FAILED
}
