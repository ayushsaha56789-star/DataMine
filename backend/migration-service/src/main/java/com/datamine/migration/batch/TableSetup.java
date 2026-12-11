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
import com.datamine.migration.service.SqlGuard;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * How one table is read and transformed: the source metadata, the row transformer and the SELECT. Rows are read in
 * primary-key order, so a resumed copy continues after exactly the rows already written.
 */
record TableSetup(
        TableMeta source,
        RowTransformer transformer,
        List<CanonicalType> readTypes,
        String selectSql,
        boolean ordered,
        List<Integer> sourceKeyPositions,
        List<Integer> outputKeyPositions) {

    static TableSetup load(Connection sourceConnection, RunContext ctx, TaskSnapshot task) throws SQLException {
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
        String sql = SqlBuilder.select(
                source,
                ctx.sourceSchema(),
                meta.name(),
                readColumns,
                readTypes,
                SqlGuard.wrap(task.whereClause()),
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
        return new TableSetup(meta, transformer, readTypes, sql, !order.isEmpty(), sourceKeys, outputKeys);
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
