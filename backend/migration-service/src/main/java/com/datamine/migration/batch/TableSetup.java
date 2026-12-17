package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.Values;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.service.SqlGuard;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * How one table is read and transformed: the source metadata, the row transformer and the SELECT. Rows are read in
 * primary-key order, so a resumed copy continues after exactly the rows already written. An incremental copy reads
 * only its window, whose values are bound to the SELECT (see {@link #window}).
 *
 * @param window null for a full copy
 */
record TableSetup(
        TableMeta source,
        RowTransformer transformer,
        List<CanonicalType> readTypes,
        String selectSql,
        Window window,
        boolean ordered,
        List<Integer> sourceKeyPositions,
        List<Integer> outputKeyPositions) {

    /**
     * @param saved the table's row, for the window the prepare step fixed (null or not windowed: full copy)
     */
    static TableSetup load(Connection sourceConnection, RunContext ctx, TaskSnapshot task, TableTask saved)
            throws SQLException {
        MetadataReader reader = new MetadataReader(sourceConnection);
        TableMeta meta = reader.table(ctx.sourceSchema(), task.sourceTable())
                .orElseThrow(() -> new IllegalStateException(
                        "Source table " + ctx.sourceSchema() + "." + task.sourceTable() + " was not found"));
        Dialect source = ctx.sourceDialect();
        TypeMapper types = ctx.types();
        RowTransformer transformer = new RowTransformer(
                meta.columns(), types::canonical, ctx.names()::column, task.columns(), task.computed());
        List<ColumnMeta> readColumns = transformer.readColumns();
        List<CanonicalType> readTypes =
                readColumns.stream().map(types::canonical).toList();
        List<String> order =
                meta.primaryKey() == null ? List.of() : meta.primaryKey().columns();
        Integer limit = task.rowLimit() == null ? null : (int) Math.min(task.rowLimit(), Integer.MAX_VALUE);
        Window window = window(ctx, task, meta, saved);
        String sql = SqlBuilder.select(
                source,
                ctx.sourceSchema(),
                meta.name(),
                readColumns,
                readTypes,
                SqlBuilder.and(SqlGuard.wrap(task.whereClause()), window == null ? null : window.condition(source)),
                order,
                limit);

        List<Integer> sourceKeys = new ArrayList<>();
        List<Integer> outputKeys = new ArrayList<>();
        for (int i = 0; i < readColumns.size(); i++) {
            if (meta.isPrimaryKeyColumn(readColumns.get(i).name())) sourceKeys.add(i);
        }
        List<RowTransformer.OutputColumn> outputs = transformer.outputColumns();
        for (int i = 0; i < outputs.size(); i++) {
            ColumnMeta src = outputs.get(i).source();
            if (src != null && meta.isPrimaryKeyColumn(src.name())) outputKeys.add(i);
        }
        return new TableSetup(meta, transformer, readTypes, sql, window, !order.isEmpty(), sourceKeys, outputKeys);
    }

    /** The window of an incremental copy, as the prepare step fixed it for this run. */
    static Window window(RunContext ctx, TaskSnapshot task, TableMeta meta, TableTask saved) {
        if (!task.incremental() || saved == null || !saved.isWindowed()) return null;
        ColumnMeta column = meta.column(task.incrementalColumn())
                .orElseThrow(() -> new IllegalStateException("Column " + task.incrementalColumn()
                        + " of the incremental copy is no longer in " + meta.name()));
        return new Window(
                column.name(),
                ctx.sourceDialect().toCanonical(column),
                saved.getWindowFrom(),
                saved.getWindowTo(),
                ctx.options().getLoadMode() == LoadMode.UPSERT);
    }

    /** "row id=42" for messages, from a source row. */
    String describeSourceRow(Object[] row) {
        List<String> names =
                transformer.readColumns().stream().map(ColumnMeta::name).toList();
        return describe(row, names, sourceKeyPositions);
    }

    /** "row id=42" for messages, from a target row. */
    String describeOutputRow(Object[] row) {
        List<String> names = transformer.outputColumns().stream()
                .map(RowTransformer.OutputColumn::name)
                .toList();
        return describe(row, names, outputKeyPositions);
    }

    private static String describe(Object[] row, List<String> names, List<Integer> keys) {
        List<Integer> shown = keys.isEmpty() && row.length > 0 ? List.of(0) : keys;
        List<String> parts = new ArrayList<>();
        for (int i : shown) parts.add(names.get(i) + "=" + Values.abbreviate(Values.asString(row[i])));
        return "row " + String.join(", ", parts);
    }
}
