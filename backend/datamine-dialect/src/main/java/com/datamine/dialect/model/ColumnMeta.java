package com.datamine.dialect.model;

import java.util.Locale;

/**
 * A column as reported by {@link java.sql.DatabaseMetaData#getColumns}.
 *
 * @param jdbcType {@link java.sql.Types} constant
 * @param typeName native type name, e.g. {@code VARCHAR2}, {@code int identity}, {@code TIMESTAMP(6) WITH TIME ZONE}
 * @param size     COLUMN_SIZE (length or precision), may be null
 * @param scale    DECIMAL_DIGITS (scale or fractional-second precision), may be null
 */
public record ColumnMeta(
        String name,
        int position,
        int jdbcType,
        String typeName,
        Integer size,
        Integer scale,
        boolean nullable,
        String defaultValue,
        boolean autoIncrement,
        String remarks) {

    /** Upper-cased type name without parentheses, modifiers or the SQL Server " identity" suffix. */
    public String baseTypeName() {
        String t = typeName == null ? "" : typeName.trim().toUpperCase(Locale.ROOT);
        t = t.replaceAll("\\s+IDENTITY$", "");
        int paren = t.indexOf('(');
        if (paren > 0) {
            String rest = t.substring(t.indexOf(')', paren) + 1).trim();
            t = t.substring(0, paren).trim() + (rest.isEmpty() ? "" : " " + rest);
        }
        return t.replaceAll("\\s+", " ").replace("\"", "");
    }

    /** Human-friendly type for UIs, e.g. {@code NUMBER(10,2)} or {@code VARCHAR2(100)}. */
    public String displayType() {
        String raw = typeName == null ? "?" : typeName.trim();
        if (raw.contains("(")) return raw;
        String base = baseTypeName();
        boolean sized = base.contains("CHAR")
                || base.contains("BINARY")
                || base.equals("RAW")
                || base.equals("BIT")
                || base.equals("GRAPHIC")
                || base.equals("VARGRAPHIC");
        boolean numeric = base.equals("NUMBER") || base.equals("NUMERIC") || base.equals("DECIMAL");
        if (numeric && size != null && size > 0) {
            return raw + "(" + size + (scale != null && scale > 0 ? "," + scale : "") + ")";
        }
        if (sized && size != null && size > 0 && size < 1_000_000) {
            return raw + "(" + size + ")";
        }
        return raw;
    }
}
