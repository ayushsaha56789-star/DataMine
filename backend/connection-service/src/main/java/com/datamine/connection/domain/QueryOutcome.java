package com.datamine.connection.domain;

/** How a query in the SQL workspace ended. */
public enum QueryOutcome {
    /** It ran and its rows were returned. */
    SUCCESS,
    /** The database reported an error. */
    FAILED,
    /** It was not run: it may change something, or is more than one statement. */
    REFUSED,
    /** The person stopped it. */
    STOPPED,
    /** It ran longer than the time limit and was stopped. */
    TIMEOUT
}
