package com.datamine.dialect.data;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/** Builds the SELECT / INSERT / COUNT statements used to move data. */
public final class SqlBuilder {

    private static final String ALIAS = "t";

    private SqlBuilder() {}

    /**
     * @param where   optional filter (without the WHERE keyword), executed on the source as written
     * @param orderBy column names to order by (usually the primary key), may be empty
     * @param limit   optional maximum number of rows
     */
    public static String select(
            Dialect dialect,
            String schema,
            String table,
            List<ColumnMeta> columns,
            List<CanonicalType> types,
            String where,
            List<String> orderBy,
            Integer limit) {
        List<String> expressions = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            expressions.add(dialect.readExpression(ALIAS, columns.get(i), types.get(i)));
        }
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(dialect.limitPrefix(limit))
                .append(String.join(", ", expressions))
                .append(" FROM ")
                .append(dialect.qualify(schema, table))
                .append(' ')
                .append(ALIAS);
        if (where != null && !where.isBlank()) sql.append(" WHERE ").append(where.trim());
        if (orderBy != null && !orderBy.isEmpty()) {
            sql.append(" ORDER BY ")
                    .append(orderBy.stream()
                            .map(c -> ALIAS + "." + dialect.quote(c))
                            .collect(Collectors.joining(", ")));
        }
        return sql.append(dialect.limitSuffix(limit)).toString();
    }

    public static String insert(Dialect dialect, String schema, String table, List<String> columns) {
        return "INSERT INTO " + dialect.qualify(schema, table) + " ("
                + columns.stream().map(dialect::quote).collect(Collectors.joining(", ")) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
    }

    /**
     * {@code UPDATE ... SET a = ?, b = ? WHERE k = ?}: the SET values are bound first, then the key values.
     *
     * @param setColumns columns to change (not empty)
     * @param keyColumns the primary key columns that find the row
     */
    public static String update(
            Dialect dialect, String schema, String table, List<String> setColumns, List<String> keyColumns) {
        if (setColumns.isEmpty()) throw new IllegalArgumentException("Nothing to update");
        return "UPDATE " + dialect.qualify(schema, table) + " SET "
                + setColumns.stream().map(c -> dialect.quote(c) + " = ?").collect(Collectors.joining(", "))
                + " WHERE " + keyMatch(dialect, null, keyColumns);
    }

    /** {@code SELECT 1 FROM ... WHERE k = ?}: whether the row with these key values exists. */
    public static String exists(Dialect dialect, String schema, String table, List<String> keyColumns) {
        return "SELECT 1 FROM " + dialect.qualify(schema, table) + " " + ALIAS + " WHERE "
                + keyMatch(dialect, ALIAS, keyColumns);
    }

    private static String keyMatch(Dialect dialect, String alias, List<String> keyColumns) {
        if (keyColumns.isEmpty()) throw new IllegalArgumentException("No key columns");
        String prefix = alias == null ? "" : alias + ".";
        return keyColumns.stream().map(c -> prefix + dialect.quote(c) + " = ?").collect(Collectors.joining(" AND "));
    }

    public static String count(Dialect dialect, String schema, String table, String where) {
        String sql = "SELECT " + dialect.countExpression() + " FROM " + dialect.qualify(schema, table) + " " + ALIAS;
        return where == null || where.isBlank() ? sql : sql + " WHERE " + where.trim();
    }

    public static String maxValue(Dialect dialect, String schema, String table, String column) {
        return "SELECT MAX(" + dialect.quote(column) + ") FROM " + dialect.qualify(schema, table);
    }

    /** The highest value of a column among the rows that pass {@code where} (written for the alias {@code t}). */
    public static String max(Dialect dialect, String schema, String table, String column, String where) {
        String sql = "SELECT MAX(" + ALIAS + "." + dialect.quote(column) + ") FROM " + dialect.qualify(schema, table)
                + " " + ALIAS;
        return where == null || where.isBlank() ? sql : sql + " WHERE " + where.trim();
    }

    /**
     * The rows of an incremental copy, for the alias {@code t} of {@link #select}, {@link #count} and {@link #max}.
     * Parameters: the lower bound (only when {@code fromBound}), then the upper bound.
     *
     * @param fromBound      false for the first copy: everything up to the upper bound, rows without a value included
     * @param inclusiveFrom  rows equal to the lower bound are read again (safe when existing rows are updated)
     */
    public static String window(Dialect dialect, String column, boolean fromBound, boolean inclusiveFrom) {
        String c = ALIAS + "." + dialect.quote(column);
        if (!fromBound) return "(" + c + " <= ? OR " + c + " IS NULL)";
        return c + (inclusiveFrom ? " >= ?" : " > ?") + " AND " + c + " <= ?";
    }

    /**
     * Rows with one of {@code rows} keys, for the alias {@code t} of {@link #select}: {@code t.id IN (?, ?)} for a
     * single key column, {@code (t.a = ? AND t.b = ?) OR (...)} for a composite key (SQL Server has no row-value
     * IN). Parameters: the key values row by row, in key-column order.
     */
    public static String keyIn(Dialect dialect, List<String> keyColumns, int rows) {
        if (keyColumns.isEmpty()) throw new IllegalArgumentException("No key columns");
        if (rows < 1) throw new IllegalArgumentException("No rows");
        if (keyColumns.size() == 1) {
            return ALIAS + "." + dialect.quote(keyColumns.getFirst()) + " IN ("
                    + String.join(", ", Collections.nCopies(rows, "?")) + ")";
        }
        String one = "(" + keyMatch(dialect, ALIAS, keyColumns) + ")";
        return String.join(" OR ", Collections.nCopies(rows, one));
    }

    /** Both conditions, each in parentheses; either may be null. */
    public static String and(String a, String b) {
        boolean hasA = a != null && !a.isBlank();
        boolean hasB = b != null && !b.isBlank();
        if (hasA && hasB) return "(" + a.trim() + ") AND (" + b.trim() + ")";
        return hasA ? a.trim() : hasB ? b.trim() : null;
    }
}
