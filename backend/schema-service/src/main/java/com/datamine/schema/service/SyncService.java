package com.datamine.schema.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.model.TableRef;
import com.datamine.dialect.sync.ExistingTable;
import com.datamine.dialect.sync.ExistingTableStrategy;
import com.datamine.dialect.sync.KeyStatement;
import com.datamine.dialect.sync.PlanAction;
import com.datamine.dialect.sync.SchemaPlan;
import com.datamine.dialect.sync.SyncOptions;
import com.datamine.dialect.sync.SyncPlanner;
import com.datamine.dialect.sync.TablePlan;
import com.datamine.schema.config.SchemaProperties;
import com.datamine.schema.domain.ApplyPhase;
import com.datamine.schema.domain.RunStatus;
import com.datamine.schema.domain.SyncRun;
import com.datamine.schema.dto.SchemaDtos.ApplyRequest;
import com.datamine.schema.dto.SchemaDtos.ApplyResult;
import com.datamine.schema.dto.SchemaDtos.EndpointRef;
import com.datamine.schema.dto.SchemaDtos.PlanSummary;
import com.datamine.schema.dto.SchemaDtos.StatementResult;
import com.datamine.schema.dto.SchemaDtos.SyncPlanDto;
import com.datamine.schema.dto.SchemaDtos.SyncRequest;
import com.datamine.schema.repository.SyncRunRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Plans a schema sync (reads both databases, compares, generates DDL) and applies it. Apply always builds the plan
 * again from the databases, so only SQL generated here is executed, never SQL sent by a browser.
 */
@Service
public class SyncService {

    private final ConnectionDirectory directory;
    private final JdbcSessions sessions;
    private final MappingRuleService rules;
    private final SyncRunRepository runs;
    private final SchemaProperties properties;
    private final AuditLogger audit;
    private final Clock clock;
    private final MeterRegistry meters;

    public SyncService(
            ConnectionDirectory directory,
            JdbcSessions sessions,
            MappingRuleService rules,
            SyncRunRepository runs,
            SchemaProperties properties,
            AuditLogger audit,
            Clock clock,
            MeterRegistry meters) {
        this.directory = directory;
        this.sessions = sessions;
        this.rules = rules;
        this.runs = runs;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
        this.meters = meters;
    }

    /** A plan and what it was made from. */
    record Planned(
            ConnectionCredentials source,
            String sourceSchema,
            ConnectionCredentials target,
            String targetSchema,
            SyncOptions options,
            SchemaPlan plan) {}

    public SyncPlanDto plan(SyncRequest request) {
        Planned p = buildPlan(request);
        SchemaPlan plan = p.plan();
        PlanSummary summary = new PlanSummary(
                plan.tables().size(),
                plan.count(PlanAction.CREATE),
                plan.count(PlanAction.ALTER),
                plan.count(PlanAction.RECREATE),
                plan.count(PlanAction.SKIP),
                plan.count(PlanAction.NONE),
                plan.warningCount(),
                plan.statementCount());
        return new SyncPlanDto(
                endpoint(p.source(), p.sourceSchema()),
                endpoint(p.target(), p.targetSchema()),
                clock.instant(),
                summary,
                plan.tables(),
                plan.foreignKeyDrops().stream().map(KeyStatement::sql).toList(),
                plan.foreignKeys().stream().map(KeyStatement::sql).toList());
    }

    public ApplyResult apply(ApplyRequest request) {
        ApplyPhase phase = request.effectivePhase();
        boolean continueOnError = Boolean.TRUE.equals(request.continueOnError());
        Planned p = buildPlan(request.toSyncRequest());
        SchemaPlan plan = p.plan();
        if (phase != ApplyPhase.FOREIGN_KEYS) requireDropConfirmation(plan, request.confirmDropTables());

        List<Group> groups = new ArrayList<>();
        if (phase != ApplyPhase.FOREIGN_KEYS) {
            plan.foreignKeyDrops().forEach(k -> groups.add(new Group(k.table(), List.of(k.sql()))));
            for (TablePlan t : plan.tables()) {
                if (!t.statements().isEmpty()) groups.add(new Group(t.targetTable(), t.statements()));
            }
        }
        if (phase != ApplyPhase.TABLES) {
            plan.foreignKeys().forEach(k -> groups.add(new Group(k.table(), List.of(k.sql()))));
        }

        SyncRun run = new SyncRun(
                p.source().id(),
                p.source().name(),
                Credentials.type(p.source()),
                p.sourceSchema(),
                p.target().id(),
                p.target().name(),
                Credentials.type(p.target()),
                p.targetSchema(),
                phase,
                p.options().existingTableStrategy(),
                plan.tables().size(),
                CurrentUser.username(),
                clock.instant());
        long started = System.nanoTime();
        int skipped = 0;
        if (!groups.isEmpty()) {
            try (Connection c = sessions.open(p.target(), false)) {
                boolean stopped = false;
                for (Group group : groups) {
                    if (stopped) {
                        skipped += group.sql().size();
                        continue;
                    }
                    for (int i = 0; i < group.sql().size(); i++) {
                        String sql = group.sql().get(i);
                        long t0 = System.nanoTime();
                        try (Statement st = c.createStatement()) {
                            st.setQueryTimeout(properties.statementTimeoutSeconds());
                            st.execute(sql);
                            if (!c.getAutoCommit()) c.commit();
                            run.addStatement(group.table(), sql, true, null, millisSince(t0));
                        } catch (SQLException e) {
                            run.addStatement(group.table(), sql, false, ConnectionTester.describe(e), millisSince(t0));
                            // the rest of this table depends on the failed statement
                            skipped += group.sql().size() - i - 1;
                            stopped = !continueOnError;
                            break;
                        }
                    }
                }
            } catch (SQLException e) {
                throw JdbcSessions.unreachable(p.target(), e); // only from closing the connection
            }
        }
        run.finish(skipped, millisSince(started));
        runs.save(run);

        String target =
                p.source().name() + "." + p.sourceSchema() + " → " + p.target().name() + "." + p.targetSchema();
        String details = phase + ": " + run.getExecuted() + " statements run, " + run.getFailed() + " failed, "
                + run.getSkipped() + " skipped";
        if (run.getStatus() == RunStatus.SUCCESS) audit.success("SCHEMA_APPLY", target, details);
        else audit.failure("SCHEMA_APPLY", target, details);
        Counter.builder("datamine.schema.applies")
                .description("Schema syncs applied to a target database, by outcome")
                .tag("outcome", run.getStatus().name().toLowerCase(Locale.ROOT))
                .register(meters)
                .increment();

        List<StatementResult> results = run.getStatements().stream()
                .map(s -> new StatementResult(s.getTable(), s.getSql(), s.isSuccess(), s.getError(), s.getDurationMs()))
                .toList();
        return new ApplyResult(
                run.getId(),
                run.getStatus(),
                run.getExecuted(),
                run.getFailed(),
                run.getSkipped(),
                run.getDurationMs(),
                results);
    }

    /** Statements that belong together: once one fails, the rest of the group is skipped. */
    private record Group(String table, List<String> sql) {}

    // ------------------------------------------------------------------ planning

    private Planned buildPlan(SyncRequest request) {
        ConnectionCredentials source =
                directory.get(request.sourceConnectionId().trim());
        ConnectionCredentials target =
                directory.get(request.targetConnectionId().trim());
        SyncOptions options = request.syncOptions();
        SyncPlanner planner = new SyncPlanner(
                Dialects.of(Credentials.type(source)),
                Dialects.of(Credentials.type(target)),
                rules.activeRules(),
                options);

        String sourceSchema;
        List<TableMeta> sourceTables;
        try (Connection c = sessions.open(source, true)) {
            MetadataReader reader = new MetadataReader(c);
            sourceSchema = resolveSchema(source, reader, request.sourceSchema(), "sourceSchema");
            List<String> wanted = cleanNames(request.tables());
            sourceTables = reader.tables(sourceSchema, wanted);
            if (!wanted.isEmpty()) {
                Set<String> found = sourceTables.stream()
                        .map(t -> t.name().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toSet());
                List<String> missing = wanted.stream()
                        .filter(n -> !found.contains(n.toUpperCase(Locale.ROOT)))
                        .toList();
                if (!missing.isEmpty()) {
                    throw ApiException.invalid(Map.of(
                            "tables",
                            "Not found in " + source.name() + "." + sourceSchema + ": " + String.join(", ", missing)));
                }
            }
            if (sourceTables.isEmpty()) {
                throw ApiException.invalid(
                        Map.of("sourceSchema", "Schema " + sourceSchema + " of " + source.name() + " has no tables"));
            }
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(source, e);
        }

        try (Connection c = sessions.open(target, true)) {
            MetadataReader reader = new MetadataReader(c);
            String targetSchema = resolveSchema(target, reader, request.targetSchema(), "targetSchema");
            if (source.id().equals(target.id()) && sourceSchema.equalsIgnoreCase(targetSchema)) {
                throw ApiException.invalid(Map.of("targetSchema", "The target is the same schema as the source"));
            }
            List<String> targetNames = reader.tables(targetSchema).stream()
                    .filter(t -> "TABLE".equals(t.type()))
                    .map(TableRef::name)
                    .toList();
            Set<String> matched = new LinkedHashSet<>();
            for (TableMeta t : sourceTables) {
                String name = planner.match(planner.targetTableName(t.name()), targetNames);
                if (name != null) matched.add(name);
            }
            Map<String, ExistingTable> existing = new HashMap<>();
            if (!matched.isEmpty()) {
                boolean mayRecreate = options.existingTableStrategy() == ExistingTableStrategy.DROP_AND_CREATE;
                for (TableMeta t : reader.tables(targetSchema, matched)) {
                    List<ReferencingKey> refs =
                            mayRecreate ? reader.referencingKeys(targetSchema, t.name()) : List.of();
                    existing.put(t.name(), new ExistingTable(t, refs));
                }
            }
            SchemaPlan plan = planner.plan(sourceTables, targetSchema, targetNames, existing);
            return new Planned(source, sourceSchema, target, targetSchema, options, plan);
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(target, e);
        }
    }

    /** Recreating deletes rows: every table the plan recreates must be named in the request. */
    private static void requireDropConfirmation(SchemaPlan plan, List<String> confirmed) {
        Set<String> ok = confirmed == null
                ? Set.of()
                : confirmed.stream()
                        .filter(n -> n != null && !n.isBlank())
                        .map(n -> n.trim().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toSet());
        List<String> unconfirmed = plan.tables().stream()
                .filter(t -> t.action() == PlanAction.RECREATE)
                .map(TablePlan::targetTable)
                .filter(n -> !ok.contains(n.toUpperCase(Locale.ROOT)))
                .toList();
        if (!unconfirmed.isEmpty()) {
            throw ApiException.invalid(Map.of(
                    "confirmDropTables",
                    "Recreating deletes all rows of " + String.join(", ", unconfirmed)
                            + ". To go ahead, list these tables in confirmDropTables"));
        }
    }

    /** The schema as the database spells it ("hr" finds Oracle's HR). */
    private static String resolveSchema(ConnectionCredentials rc, MetadataReader reader, String schema, String field)
            throws SQLException {
        String wanted = schema.trim();
        List<String> all = reader.schemas(true);
        for (String s : all) if (s.equals(wanted)) return s;
        for (String s : all) if (s.equalsIgnoreCase(wanted)) return s;
        throw ApiException.invalid(Map.of(field, "Schema " + wanted + " was not found in " + rc.name()));
    }

    private static List<String> cleanNames(List<String> names) {
        if (names == null) return List.of();
        return names.stream()
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static EndpointRef endpoint(ConnectionCredentials rc, String schema) {
        return new EndpointRef(rc.id(), rc.name(), Credentials.type(rc), schema);
    }

    private static long millisSince(long nanos) {
        return (System.nanoTime() - nanos) / 1_000_000;
    }
}
