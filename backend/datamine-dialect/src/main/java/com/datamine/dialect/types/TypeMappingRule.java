package com.datamine.dialect.types;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.model.ColumnMeta;

import java.util.Locale;

/**
 * A user-defined override: columns whose native base type is {@code sourceTypeName} (on {@code sourceDb}, or any engine
 * when null) get {@code targetDefinition} on {@code targetDb} (or any engine when null).
 * The definition may use {@code {length}}, {@code {precision}} and {@code {scale}} placeholders.
 */
public record TypeMappingRule(
        DatabaseType sourceDb, String sourceTypeName, DatabaseType targetDb, String targetDefinition) {

    public boolean matches(DatabaseType source, ColumnMeta column, DatabaseType target) {
        if (sourceDb != null && sourceDb != source) return false;
        if (targetDb != null && targetDb != target) return false;
        return sourceTypeName != null
                && sourceTypeName.trim().toUpperCase(Locale.ROOT).equals(column.baseTypeName());
    }

    public String render(ColumnMeta column) {
        String size = column.size() == null ? "" : String.valueOf(column.size());
        String scale = column.scale() == null || column.scale() < 0 ? "0" : String.valueOf(column.scale());
        return targetDefinition
                .replace("{length}", size)
                .replace("{precision}", size)
                .replace("{scale}", scale);
    }
}
