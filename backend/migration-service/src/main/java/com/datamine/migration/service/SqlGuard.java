package com.datamine.migration.service;

/**
 * Row filters are SQL written by the user and run on the source as the WHERE part of one SELECT. Statement
 * separators and comments are refused, so a filter cannot end the SELECT and start another statement.
 */
public final class SqlGuard {

    private SqlGuard() {}

    /** Why the filter is refused, or null when it is acceptable (or blank). */
    public static String whereProblem(String where) {
        if (where == null || where.isBlank()) return null;
        if (where.contains(";")) return "A filter cannot contain ';'";
        if (where.contains("--") || where.contains("/*") || where.contains("*/")) {
            return "A filter cannot contain comments (-- or /* */)";
        }
        return null;
    }

    /** The filter wrapped in parentheses, so nothing in it changes how the rest of the query is read. */
    public static String wrap(String where) {
        return where == null || where.isBlank() ? null : "(" + where.trim() + ")";
    }
}
