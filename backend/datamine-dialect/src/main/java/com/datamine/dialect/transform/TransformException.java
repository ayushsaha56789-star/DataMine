package com.datamine.dialect.transform;

/** A transform could not be applied to one row's value. The row is skipped or fails the table. */
public class TransformException extends RuntimeException {

    public TransformException(String message) {
        super(message);
    }

    public TransformException(String message, Throwable cause) {
        super(message, cause);
    }
}
