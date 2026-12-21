package com.datamine.common.retention;

import java.util.List;

/**
 * Rows of one table that a retention rule removes: those {@code where} selects, each {@code ?} in it standing for
 * the cutoff time. The rows of other tables that belong to them ({@link Child}) are archived and removed first.
 *
 * @param table     the table
 * @param key       the columns that identify a row (one, unless the table has a composite key)
 * @param where     the condition, in SQL that H2 and PostgreSQL both understand
 * @param localTime the cutoff is compared with a {@code timestamp} without time zone, written in this computer's
 *                  zone (Spring Batch's tables), instead of a {@code timestamp with time zone}
 * @param children  rows of other tables to remove with these (only for a one-column key)
 */
public record Rows(String table, List<String> key, String where, boolean localTime, List<Child> children) {

    public Rows {
        key = List.copyOf(key);
        children = List.copyOf(children);
        if (key.isEmpty()) throw new IllegalArgumentException(table + ": a key is needed");
        if (!children.isEmpty() && key.size() != 1) {
            throw new IllegalArgumentException(table + ": rows with children need a one-column key");
        }
    }

    public static Rows of(String table, String key, String where) {
        return new Rows(table, List.of(key), where, false, List.of());
    }

    /** Rows identified by several columns together. */
    public static Rows keyed(String table, List<String> key, String where) {
        return new Rows(table, key, where, false, List.of());
    }

    /** The cutoff is compared with a {@code timestamp} without time zone (see {@code localTime}). */
    public Rows inLocalTime() {
        return new Rows(table, key, where, true, children);
    }

    public Rows with(Child... more) {
        return new Rows(table, key, where, localTime, List.of(more));
    }

    /**
     * Rows of {@code table} whose {@code parentColumn} holds the key of a removed row.
     *
     * @param key the child's own key, needed only when it has children itself
     */
    public record Child(String table, String parentColumn, String key, List<Child> children) {

        public Child {
            children = List.copyOf(children);
            if (!children.isEmpty() && key == null) {
                throw new IllegalArgumentException(table + ": rows with children need a key");
            }
        }

        public static Child of(String table, String parentColumn) {
            return new Child(table, parentColumn, null, List.of());
        }

        public static Child of(String table, String parentColumn, String key, Child... children) {
            return new Child(table, parentColumn, key, List.of(children));
        }
    }
}
