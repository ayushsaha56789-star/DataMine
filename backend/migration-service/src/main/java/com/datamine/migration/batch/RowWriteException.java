package com.datamine.migration.batch;

/** Writing rows to the target failed; when maxErrorRows allows, the row is skipped and logged. */
public class RowWriteException extends RuntimeException {

    public RowWriteException(String message, Throwable cause) {
        super(message, cause);
    }
}
