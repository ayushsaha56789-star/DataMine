package com.datamine.dialect.model;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

public record TableMeta(
        String schema,
        String name,
        String type,
        String remarks,
        List<ColumnMeta> columns,
        PrimaryKeyMeta primaryKey,
        List<IndexMeta> indexes,
        List<ForeignKeyMeta> foreignKeys) {

    public Optional<ColumnMeta> column(String columnName) {
        return columns.stream()
                .filter(c -> c.name().equalsIgnoreCase(columnName))
                .findFirst();
    }

    public boolean isPrimaryKeyColumn(String columnName) {
        return primaryKey != null && primaryKey.columns().stream().anyMatch(c -> c.equalsIgnoreCase(columnName));
    }

    public String key() {
        return (schema == null ? "" : schema.toUpperCase(Locale.ROOT)) + "." + name.toUpperCase(Locale.ROOT);
    }
}
