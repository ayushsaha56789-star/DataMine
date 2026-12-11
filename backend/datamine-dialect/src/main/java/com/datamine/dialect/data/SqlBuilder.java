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

    public static String count(Dialect dialect, String schema, String table, String where) {
        String sql = "SELECT " + dialect.countExpression() + " FROM " + dialect.qualify(schema, table) + " " + ALIAS;
        return where == null || where.isBlank() ? sql : sql + " WHERE " + where.trim();
    }

    public static String maxValue(Dialect dialect, String schema, String table, String column) {
        return "SELECT MAX(" + dialect.quote(column) + ") FROM " + dialect.qualify(schema, table);
    }
}
