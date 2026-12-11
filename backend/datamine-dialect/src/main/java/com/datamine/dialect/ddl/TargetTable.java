package com.datamine.dialect.ddl;

import java.util.List;
import java.util.Optional;

/** The target-side model of one table, ready for DDL generation and for writing rows. */
public record TargetTable(
        String schema,
        String name,
        String sourceSchema,
        String sourceName,
        List<TargetColumn> columns,
        String primaryKeyName,
        List<String> primaryKeyColumns,
        List<TargetIndex> indexes,
        List<TargetForeignKey> foreignKeys,
        List<String> warnings) {

    public Optional<TargetColumn> column(String name) {
        return columns.stream().filter(c -> c.name().equalsIgnoreCase(name)).findFirst();
    }

    public boolean hasIdentity() {
        return columns.stream().anyMatch(TargetColumn::identity);
    }
}
