package com.datamine.dialect.ddl;

import com.datamine.dialect.Dialect;

import java.util.List;

/** Renders a {@link TargetTable} as DDL statements for its target engine. */
public final class DdlGenerator {

    private final Dialect target;

    public DdlGenerator(Dialect target) {
        this.target = target;
    }

    public String createTable(TargetTable table) {
        List<String> definitions =
                table.columns().stream().map(this::columnDefinition).toList();
        return target.createTable(qualified(table), definitions, table.primaryKeyName(), table.primaryKeyColumns());
    }

    public List<String> createIndexes(TargetTable table) {
        return table.indexes().stream()
                .map(ix -> target.createIndex(
                        table.schema(), ix.name(), qualified(table), ix.unique(), ix.columns(), ix.descending()))
                .toList();
    }

    public List<String> foreignKeys(TargetTable table) {
        return table.foreignKeys().stream()
                .map(fk -> target.addForeignKey(
                        qualified(table),
                        fk.name(),
                        fk.columns(),
                        target.qualify(fk.refSchema(), fk.refTable()),
                        fk.refColumns(),
                        fk.onDelete()))
                .toList();
    }

    /** ALTER TABLE ... ADD for a column missing on an existing table (always nullable, never identity). */
    public String addColumn(TargetTable table, TargetColumn column) {
        return target.addColumn(
                qualified(table),
                target.columnDefinition(
                        target.quote(column.name()),
                        column.type().definition(),
                        column.defaultExpression(),
                        false,
                        true));
    }

    public String dropTable(TargetTable table) {
        return target.dropTable(qualified(table));
    }

    public String columnDefinition(TargetColumn column) {
        return target.columnDefinition(
                target.quote(column.name()),
                column.type().definition(),
                column.defaultExpression(),
                column.identity(),
                column.nullable());
    }

    public String qualified(TargetTable table) {
        return target.qualify(table.schema(), table.name());
    }
}
