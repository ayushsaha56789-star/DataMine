package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.ddl.DdlGenerator;
import com.datamine.dialect.ddl.DdlOptions;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.ddl.TableModelBuilder;
import com.datamine.dialect.ddl.TargetTable;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.sync.KeyStatement;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationOptions;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.domain.Validation;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.TableTaskRepository;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.MigrationLogger;
import com.datamine.migration.service.SpecJson;

import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Last step, after every table is copied: indexes and foreign keys for the tables this run created (adding them
 * after the data is much faster, and rows can be copied in any order), identity columns moved past the copied
 * values, and row counts checked. A problem here is logged as a warning and does not fail the migration.
 */
final class FinalizeTasklet implements Tasklet {

    private final RunContext ctx;
    private final JdbcSessions sessions;
    private final TableTaskRepository tables;
    private final MigrationRepository migrations;
    private final SpecJson json;
    private final MigrationLogger logger;
    private final MigrationProperties properties;

    FinalizeTasklet(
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

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) throws Exception {
        long id = ctx.migrationId();
        MigrationOptions options = ctx.options();
        Dialect target = ctx.targetDialect();
        Map<Long, TableTask> state = new HashMap<>();
        tables.findByMigration(id).forEach(t -> state.put(t.getId(), t));
        int timeoutMs = (int) properties.queryTimeout().plusMinutes(1).toMillis();
        int warnings = 0;

        try (Connection src = sessions.open(ctx.source(), true, true, timeoutMs);
                Connection tgt = sessions.open(ctx.target(), false, true, timeoutMs)) {
            // indexes and foreign keys of the tables this run created
            boolean structure = options.isIncludeIndexes() || options.isApplyForeignKeys();
            List<TaskSnapshot> created = ctx.tables().stream()
                    .filter(t -> state.get(t.id()) != null && state.get(t.id()).isCreatedTable())
                    .toList();
            if (structure && !created.isEmpty()) {
                TypeMapper types = ctx.types();
                NameMapper names = ctx.names();
                TableModelBuilder builder = new TableModelBuilder(
                        types,
                        names,
                        new DdlOptions(true, options.isIncludeIndexes(), options.isApplyForeignKeys(), true, true));
                DdlGenerator ddl = new DdlGenerator(target);
                Map<String, String> targetBySource = new HashMap<>();
                ctx.tables()
                        .forEach(t -> targetBySource.put(t.sourceTable().toUpperCase(Locale.ROOT), t.targetTable()));
                MetadataReader sourceMeta = new MetadataReader(src);
                List<TargetTable> models = new ArrayList<>();
                for (TaskSnapshot task : created) {
                    TableMeta meta = sourceMeta
                            .table(ctx.sourceSchema(), task.sourceTable())
                            .orElse(null);
                    if (meta == null) continue;
                    RowTransformer rows = new RowTransformer(
                            meta.columns(), types::canonical, names::column, task.columns(), task.computed());
                    models.add(builder.build(
                            meta,
                            ctx.targetSchema(),
                            task.targetTable(),
                            rows,
                            ref -> targetBySource.get(ref.toUpperCase(Locale.ROOT))));
                }
                for (TargetTable model : models) {
                    for (String sql : ddl.createIndexes(model)) {
                        warnings += run(tgt, model.sourceName(), sql, "Index added", "Index not added");
                    }
                }
                for (TargetTable model : models) {
                    for (String sql : ddl.foreignKeys(model)) {
                        warnings += run(tgt, model.sourceName(), sql, "Foreign key added", "Foreign key not added");
                    }
                }
            }

            // keys of existing tables that were removed for the load
            List<KeyStatement> pending = json.keys(
                    migrations.findById(id).map(Migration::getPendingKeysJson).orElse(null));
            for (KeyStatement key : pending) {
                warnings += run(tgt, key.table(), key.sql(), "Foreign key restored", "Foreign key not restored");
            }
            if (!pending.isEmpty()) migrations.setPendingKeys(id, null);

            MetadataReader targetMeta = new MetadataReader(tgt);
            for (TaskSnapshot task : ctx.tables()) {
                TableTask t = state.get(task.id());
                if (t == null) continue;
                TableMeta table =
                        targetMeta.table(ctx.targetSchema(), task.targetTable()).orElse(null);
                if (table == null) continue;
                String qualified = target.qualify(ctx.targetSchema(), table.name());

                if (options.isResetIdentity() && t.getRowsWritten() > 0) {
                    for (ColumnMeta column : table.columns()) {
                        if (!column.autoIncrement()) continue;
                        warnings += resetIdentity(tgt, target, task, table, column, qualified);
                    }
                }

                if (options.isValidateRowCounts()) {
                    long count = count(tgt, SqlBuilder.count(target, ctx.targetSchema(), table.name(), null));
                    // rows that updated an existing row (UPSERT) did not add one
                    long expected = t.getTargetCountBefore() + t.getRowsInserted();
                    Validation result = count == expected ? Validation.MATCH : Validation.MISMATCH;
                    tables.validated(task.id(), result, count);
                    if (result == Validation.MATCH) {
                        logger.info(id, task.sourceTable(), "Row count checked: " + count + " rows on the target");
                    } else {
                        warnings++;
                        logger.warn(
                                id,
                                task.sourceTable(),
                                "Row count differs: the target has " + count + " rows, expected " + expected
                                        + " (rows written by another process, or a trigger?)");
                    }
                }
            }
        }
        if (warnings > 0) migrations.addWarnings(id, warnings);
        logger.info(id, null, "Finishing step done" + (warnings == 0 ? "" : " with " + warnings + " warning(s)"));
        return RepeatStatus.FINISHED;
    }

    private int resetIdentity(
            Connection tgt, Dialect target, TaskSnapshot task, TableMeta table, ColumnMeta column, String qualified) {
        try {
            Long max = null;
            try (Statement st = tgt.createStatement();
                    ResultSet rs = st.executeQuery(
                            SqlBuilder.maxValue(target, ctx.targetSchema(), table.name(), column.name()))) {
                if (rs.next()) {
                    long v = rs.getLong(1);
                    if (!rs.wasNull()) max = v;
                }
            }
            if (max == null) return 0;
            for (String sql :
                    target.resetIdentity(qualified, ctx.targetSchema(), table.name(), column.name(), max + 1)) {
                try (Statement st = tgt.createStatement()) {
                    st.setQueryTimeout(properties.queryTimeoutSeconds());
                    st.execute(sql);
                }
            }
            logger.info(ctx.migrationId(), task.sourceTable(), "Identity " + column.name() + " continues after " + max);
            return 0;
        } catch (SQLException e) {
            logger.warn(
                    ctx.migrationId(),
                    task.sourceTable(),
                    "Identity " + column.name() + " not moved: " + ConnectionTester.describe(e));
            return 1;
        }
    }

    /** Runs one statement; returns 1 (a warning) when it fails. */
    private int run(Connection c, String table, String sql, String done, String failed) {
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(properties.queryTimeoutSeconds());
            st.execute(sql);
            logger.info(ctx.migrationId(), table, done + ": " + sql);
            return 0;
        } catch (SQLException e) {
            logger.warn(ctx.migrationId(), table, failed + ": " + ConnectionTester.describe(e) + " — " + sql);
            return 1;
        }
    }

    private long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(properties.queryTimeoutSeconds());
            try (ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }
}
