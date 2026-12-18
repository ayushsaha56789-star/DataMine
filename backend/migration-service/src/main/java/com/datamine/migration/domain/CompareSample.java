package com.datamine.migration.domain;

import java.util.List;

/**
 * One row a data compare found wrong, kept to show (stored as JSON with its table).
 *
 * @param kind    MISSING (not on the target), DIFFERENT (on both, with other values) or EXTRA (only on the target)
 * @param key     the row's key as text, such as {@code id=42}
 * @param columns the columns that differ, with both values (DIFFERENT only)
 */
public record CompareSample(String kind, String key, List<Difference> columns) {

    public static final String MISSING = "MISSING";
    public static final String DIFFERENT = "DIFFERENT";
    public static final String EXTRA = "EXTRA";

    /**
     * @param source the value the migration writes (the source value after the column's transforms), as text
     * @param target the value on the target, as text (null: NULL)
     */
    public record Difference(String column, String source, String target) {}
}
