package com.datamine.schema.domain;

/** Outcome of applying a plan: every statement worked, some did, or none did. */
public enum RunStatus {
    SUCCESS,
    PARTIAL,
    FAILED
}
