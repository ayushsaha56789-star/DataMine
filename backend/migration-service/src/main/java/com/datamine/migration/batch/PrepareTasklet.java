package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.ValueReader;
import com.datamine.dialect.data.Watermarks;
import com.datamine.dialect.ddl.DdlGenerator;
import com.datamine.dialect.ddl.DdlOptions;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.ddl.TableModelBuilder;
import com.datamine.dialect.ddl.TargetTable;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.sync.KeyStatement;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.TableTaskRepository;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.MigrationLogger;
import com.datamine.migration.service.SpecJson;
import com.datamine.migration.service.SqlGuard;

import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * First step of a run: checks every table, creates missing target tables (with the column settings applied; indexes
 * and foreign keys come after the data), empties the targets for TRUNCATE_INSERT, fixes the window of incremental
 * copies and counts the source rows for the progress bars. On a resume it is skipped once it has completed, so
 * nothing is emptied twice and the windows stay as they were.
 */
final class PrepareTasklet implements Tasklet {

    private final RunContext ctx;
    private final JdbcSessions sessions;
    private final TableTaskRepository tables;
    private final MigrationRepository migrations;
    private final SpecJson json;
    private final MigrationLogger logger;
    private final MigrationProperties properties;

    PrepareTasklet(
            RunContext ctx,
            JdbcSessions sessions,
            TableTaskRepository tables,
            MigrationRepository migrations,
            SpecJson json,
            MigrationLogger logger,
            MigrationProperties properties) {
        this.ctx = ctx;
        this.sessions = sessions;
        this.tables = tables;
        this.migrations = migrations;
        this.json = json;
        this.logger = logger;
        this.properties = properties;
    }

    private record Prepared(TaskSnapshot task, String targetName, long rowsTotal, boolean created, Window window) {}

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) throws Exception {
        long id = ctx.migrationId();
        if (!ctx.rulesAvailable()) {
            logger.warn(
                    id,
                    null,
                    "schema-service could not be reached: custom type rules are not applied to the"
                            + " tables this run creates");
        }
        Dialect source = ctx.sourceDialect();
        Dialect target = ctx.targetDialect();
        TypeMapper types = ctx.types();
        NameMapper names = ctx.names();
        TableModelBuilder builder = new TableModelBuilder(types, names, new DdlOptions(true, false, false, true, true));
        DdlGenerator ddl = new DdlGenerator(target);
        Map<String, String> targetBySource = new HashMap<>();
        ctx.tables().forEach(t -> targetBySource.put(t.sourceTable().toUpperCase(Locale.ROOT), t.targetTable()));
        int timeoutMs = (int) properties.queryTimeout().plusMinutes(1).toMillis();

        try (Connection src = sessions.open(ctx.source(), true, true, timeoutMs);
                Connection tgt = sessions.open(ctx.target(), false, true, timeoutMs)) {
            MetadataReader sourceMeta = new MetadataReader(src);
            MetadataReader targetMeta = new MetadataReader(tgt);
            List<Prepared> prepared = new ArrayList<>();
            Map<String, TaskSnapshot> toEmpty = new LinkedHashMap<>();
            List<String> existingTargets = new ArrayList<>();
            // Every source table first, so that keys referencing an identity get the same type (see linkKeys).
            Map<Long, TableMeta> sources = new LinkedHashMap<>();
            for (TaskSnapshot task : ctx.tables()) {
                sources.put(
                        task.id(),
                        sourceMeta
                                .table(ctx.sourceSchema(), task.sourceTable())
                                .orElseThrow(() -> new IllegalStateException("Source table " + ctx.sourceSchema() + "."
                                        + task.sourceTable() + " was not found")));
            }
            builder.linkKeys(sources.values());
            for (TaskSnapshot task : ctx.tables()) {
                TableMeta meta = sources.get(task.id());
                RowTransformer rows = new RowTransformer(
                        meta.columns(), types::canonical, names::column, task.columns(), task.computed());
                Optional<TableMeta> existing = targetMeta.table(ctx.targetSchema(), task.targetTable());
                boolean created = false;
                String targetName = task.targetTable();
                if (existing.isEmpty()) {
                    if (!ctx.options().isCreateMissingTables()) {
                        throw new IllegalStateException("Target table " + ctx.targetSchema() + "." + task.targetTable()
                                + " does not exist. Turn on \"create missing tables\" or create it first.");
                    }
                    TargetTable model = builder.build(
                            meta,
                            ctx.targetSchema(),
                            task.targetTable(),
                            rows,
                            ref -> targetBySource.get(ref.toUpperCase(Locale.ROOT)));
                    execute(tgt, ddl.createTable(model));
                    created = true;
                    logger.info(id, task.sourceTable(), "Created table " + ctx.targetSchema() + "." + model.name());
                    model.warnings().forEach(w -> logger.warn(id, task.sourceTable(), w));
                } else {
                    TableMeta table = existing.get();
                    targetName = table.name();
                    existingTargets.add(targetName);
                    List<String> missing = rows.outputColumns().stream()
                            .map(RowTransformer.OutputColumn::name)
                            .filter(n -> table.column(n).isEmpty())
                            .toList();
                    if (!missing.isEmpty()) {
                        throw new IllegalStateException("Target table " + table.name() + " has no column "
                                + String.join(", ", missing)
                                + ". Add the columns (for example with Schema sync) or change the column settings.");
                    }
                    if (ctx.options().getLoadMode() == LoadMode.TRUNCATE_INSERT) toEmpty.put(targetName, task);
                    if (ctx.options().getLoadMode() == LoadMode.UPSERT) checkKey(table, rows);
                }
                Window window = window(src, meta, task);
                String where = SqlGuard.wrap(task.whereClause());
                long total = window == null
                        ? count(src, SqlBuilder.count(source, ctx.sourceSchema(), meta.name(), where), null)
                        : count(
                                src,
                                SqlBuilder.count(
                                        source,
                                        ctx.sourceSchema(),
                                        meta.name(),
                                        SqlBuilder.and(where, window.condition(source))),
                                window);
                if (task.rowLimit() != null) total = Math.min(total, task.rowLimit());
                prepared.add(new Prepared(task, targetName, total, created, window));
            }

            removeForeignKeys(tgt, target, targetMeta, existingTargets);
            emptyTables(tgt, target, toEmpty);

            for (Prepared p : prepared) {
                long before = p.created() || toEmpty.containsKey(p.targetName())
                        ? 0
                        : count(tgt, SqlBuilder.count(target, ctx.targetSchema(), p.targetName(), null), null);
                tables.prepared(p.task().id(), p.rowsTotal(), before, p.created());
                if (p.window() != null) {
                    tables.windowed(p.task().id(), p.window().from(), p.window().to());
                    logger.info(id, p.task().sourceTable(), p.window().describe() + " (" + p.rowsTotal() + " rows)");
                }
            }
            long rows = prepared.stream().mapToLong(Prepared::rowsTotal).sum();
            logger.info(id, null, "Prepared " + prepared.size() + " tables, " + rows + " rows to copy");
        }
        return RepeatStatus.FINISHED;
    }

    /**
     * The window of an incremental copy: from the mark of the last completed copy up to the column's highest value
     * now (among the rows the filter passes). Null for full copies. A TRUNCATE_INSERT run always copies everything.
     */
    private Window window(Connection src, TableMeta meta, TaskSnapshot task) throws SQLException {
        if (!task.incremental() || ctx.options().getLoadMode() == LoadMode.TRUNCATE_INSERT) return null;
        Dialect source = ctx.sourceDialect();
        ColumnMeta column = meta.column(task.incrementalColumn())
                .orElseThrow(() -> new IllegalStateException("Column " + task.incrementalColumn()
                        + " of the incremental copy is no longer in the source table " + meta.name()));
        CanonicalType type = source.toCanonical(column);
        if (!Watermarks.supports(type.kind())) {
            throw new IllegalStateException("Column " + column.name() + " of " + meta.name() + " is now "
                    + type.kind().name().toLowerCase(Locale.ROOT)
                    + ": an incremental copy needs a number, date or timestamp column");
        }
        String from = task.lastMark();
        if (from != null) {
            try {
                Watermarks.decode(from, type.kind());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(meta.name() + ": " + e.getMessage(), e);
            }
        }
        String to;
        try (Statement st = src.createStatement()) {
            st.setQueryTimeout(properties.queryTimeoutSeconds());
            String sql = SqlBuilder.max(
                    source, ctx.sourceSchema(), meta.name(), column.name(), SqlGuard.wrap(task.whereClause()));
            try (ResultSet rs = st.executeQuery(sql)) {
                Object max = rs.next() ? ValueReader.read(rs, 1, type) : null;
                to = max == null ? null : Watermarks.encode(max);
            }
        }
        boolean upsert = ctx.options().getLoadMode() == LoadMode.UPSERT;
        if (from != null && to != null && Watermarks.compare(to, from, type.kind()) < 0) {
            logger.warn(
                    ctx.migrationId(),
                    task.sourceTable(),
                    "The highest " + column.name() + " in the source (" + to + ") is below where the last copy"
                            + " stopped (" + from + "), so no rows are read. If the source table was reloaded, reset"
                            + " the incremental copy to read it again.");
        }
        return new Window(column.name(), type, from, to, upsert);
    }

    /** Insert or update finds target rows by their primary key: it must exist and be among the copied columns. */
    private static void checkKey(TableMeta table, RowTransformer rows) {
        List<String> key =
                table.primaryKey() == null ? List.of() : table.primaryKey().columns();
        if (key.isEmpty()) {
            throw new IllegalStateException("Insert or update needs a primary key on the target table " + table.name()
                    + " to find existing rows, and it has none. Add one, or use another load mode.");
        }
        List<String> absent = key.stream()
                .filter(k ->
                        rows.outputColumns().stream().noneMatch(o -> o.name().equalsIgnoreCase(k)))
                .toList();
        if (!absent.isEmpty()) {
            throw new IllegalStateException("Insert or update finds rows by the primary key of " + table.name()
                    + ", but " + String.join(", ", absent) + " is not among the copied columns");
        }
    }

    /**
     * Foreign keys on, or pointing to, the existing target tables are removed for the load, so tables can be copied
     * in parallel and in any order, and added back by the finishing step. They are put on record (in their own
     * transaction) before anything is removed, merged with keys a failed earlier run did not restore yet.
     */
    private void removeForeignKeys(Connection tgt, Dialect target, MetadataReader targetMeta, List<String> existing)
            throws SQLException {
        if (existing.isEmpty()) return;
        long id = ctx.migrationId();
        String schema = ctx.targetSchema();
        List<KeyStatement> pending = new ArrayList<>(json.keys(
                migrations.findById(id).map(Migration::getPendingKeysJson).orElse(null)));
        Set<String> recorded = new HashSet<>();
        pending.forEach(k -> recorded.add(k.sql()));
        List<KeyStatement> drops = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String table : existing) {
            List<ReferencingKey> keys = new ArrayList<>();
            for (ForeignKeyMeta fk : targetMeta.foreignKeys(schema, table))
                keys.add(new ReferencingKey(schema, table, fk));
            keys.addAll(targetMeta.referencingKeys(schema, table));
            for (ReferencingKey k : keys) {
                String childSchema = k.schema() == null ? schema : k.schema();
                if (!seen.add((childSchema + "." + k.table() + "." + k.key().name()).toUpperCase(Locale.ROOT)))
                    continue;
                String child = target.qualify(childSchema, k.table());
                ForeignKeyMeta fk = k.key();
                String add = target.addForeignKey(
                        child,
                        fk.name(),
                        fk.columns(),
                        target.qualify(fk.refSchema() == null ? schema : fk.refSchema(), fk.refTable()),
                        fk.refColumns(),
                        fk.onDelete());
                if (recorded.add(add)) pending.add(new KeyStatement(k.table(), add));
                drops.add(new KeyStatement(k.table(), target.dropForeignKey(child, fk.name())));
            }
        }
        if (drops.isEmpty()) return;
        migrations.setPendingKeys(id, json.write(pending));
        for (KeyStatement drop : drops) execute(tgt, drop.sql());
        logger.info(
                id,
                null,
                "Removed " + drops.size() + " foreign key(s) of existing target tables for the load;"
                        + " they are added back at the end");
    }

    /**
     * TRUNCATE, or DELETE when the engine refuses (for example a table other tables point to). Tables are retried in
     * passes, so a parent is emptied after the children that point to it.
     */
    private void emptyTables(Connection tgt, Dialect target, Map<String, TaskSnapshot> toEmpty) throws SQLException {
        List<String> pending = new ArrayList<>(toEmpty.keySet());
        SQLException last = null;
        while (!pending.isEmpty()) {
            List<String> failed = new ArrayList<>();
            for (String table : pending) {
                String qualified = target.qualify(ctx.targetSchema(), table);
                try {
                    execute(tgt, target.truncate(qualified));
                } catch (SQLException truncateFailed) {
                    try {
                        execute(tgt, target.deleteAll(qualified));
                    } catch (SQLException deleteFailed) {
                        failed.add(table);
                        last = deleteFailed;
                        continue;
                    }
                }
                logger.info(ctx.migrationId(), toEmpty.get(table).sourceTable(), "Emptied target table " + table);
            }
            if (failed.size() == pending.size()) {
                throw new IllegalStateException(
                        "Cannot empty target table " + failed.getFirst() + ": " + ConnectionTester.describe(last),
                        last);
            }
            pending = failed;
        }
    }

    private void execute(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(properties.queryTimeoutSeconds());
            st.execute(sql);
        }
    }

    /** @param window its values are bound to the statement; null when it has no parameters */
    private long count(Connection c, String sql, Window window) throws SQLException {
        if (window == null) {
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(properties.queryTimeoutSeconds());
                try (ResultSet rs = st.executeQuery(sql)) {
                    return rs.next() ? rs.getLong(1) : 0;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(properties.queryTimeoutSeconds());
            window.bind(ps, 1, ctx.sourceDialect());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }
}
