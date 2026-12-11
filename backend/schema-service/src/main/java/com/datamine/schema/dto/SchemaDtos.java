package com.datamine.schema.dto;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.IdentifierCase;
import com.datamine.dialect.ddl.NameCase;
import com.datamine.dialect.sync.ExistingTableStrategy;
import com.datamine.dialect.sync.SyncOptions;
import com.datamine.dialect.sync.TablePlan;
import com.datamine.schema.domain.ApplyPhase;
import com.datamine.schema.domain.RunStatus;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/** Request and response bodies of {@code /api/schema}. */
public final class SchemaDtos {

    private SchemaDtos() {}

    public record DialectInfo(
            DatabaseType type, String label, int maxIdentifierLength, IdentifierCase identifierCase) {}

    /** One row of the type-mapping matrix. {@code canonical} is the engine-neutral type in between. */
    public record TypeMappingRow(
            String sourceType, String canonical, String targetType, boolean lossy, String note, boolean ruleApplied) {}

    public record MappingRuleRequest(
            DatabaseType sourceDb,

            @NotBlank(message = "Enter the source type name, e.g. NUMBER")
            @Size(max = 60, message = "Use at most 60 characters")
            String sourceTypeName,

            DatabaseType targetDb,

            @NotBlank(message = "Enter the target type, e.g. NUMERIC({precision},{scale})")
            @Size(max = 200, message = "Use at most 200 characters")
            String targetDefinition,

            @Size(max = 500, message = "Use at most 500 characters")
            String description) {}

    public record MappingRuleDto(
            Long id,
            DatabaseType sourceDb,
            String sourceTypeName,
            DatabaseType targetDb,
            String targetDefinition,
            String description,
            String createdBy,
            Instant createdAt) {}

    /** Every field may be left out; the defaults are shown. */
    public record SyncOptionsDto(
            NameCase nameCase,
            Boolean includePrimaryKeys,
            Boolean includeIndexes,
            Boolean includeForeignKeys,
            Boolean includeDefaults,
            Boolean includeIdentity,
            ExistingTableStrategy existingTableStrategy) {

        public SyncOptions toOptions() {
            return new SyncOptions(
                    nameCase,
                    !Boolean.FALSE.equals(includePrimaryKeys),
                    !Boolean.FALSE.equals(includeIndexes),
                    !Boolean.FALSE.equals(includeForeignKeys),
                    !Boolean.FALSE.equals(includeDefaults),
                    !Boolean.FALSE.equals(includeIdentity),
                    existingTableStrategy);
        }
    }

    public record SyncRequest(
            @NotBlank(message = "Choose the source connection")
            String sourceConnectionId,

            @NotBlank(message = "Choose the source schema") @Size(max = 128)
            String sourceSchema,

            @NotBlank(message = "Choose the target connection")
            String targetConnectionId,

            @NotBlank(message = "Choose the target schema") @Size(max = 128)
            String targetSchema,

            @Size(max = 5000, message = "Use at most 5000 tables per sync")
            List<String> tables,

            @Valid SyncOptionsDto options) {

        public SyncOptions syncOptions() {
            return options == null ? SyncOptions.defaults() : options.toOptions();
        }
    }

    /**
     * {@link SyncRequest} plus what to apply. The plan is generated again on the server; SQL from the browser is
     * never executed. Tables the plan recreates (drop and create, rows are lost) must be listed in
     * {@code confirmDropTables}.
     */
    public record ApplyRequest(
            @NotBlank(message = "Choose the source connection")
            String sourceConnectionId,

            @NotBlank(message = "Choose the source schema") @Size(max = 128)
            String sourceSchema,

            @NotBlank(message = "Choose the target connection")
            String targetConnectionId,

            @NotBlank(message = "Choose the target schema") @Size(max = 128)
            String targetSchema,

            @Size(max = 5000, message = "Use at most 5000 tables per sync")
            List<String> tables,

            @Valid SyncOptionsDto options,
            ApplyPhase phase,
            Boolean continueOnError,
            List<String> confirmDropTables) {

        public SyncRequest toSyncRequest() {
            return new SyncRequest(sourceConnectionId, sourceSchema, targetConnectionId, targetSchema, tables, options);
        }

        public ApplyPhase effectivePhase() {
            return phase == null ? ApplyPhase.ALL : phase;
        }
    }

    public record EndpointRef(String connectionId, String connectionName, DatabaseType type, String schema) {}

    public record PlanSummary(
            int tables,
            long create,
            long alter,
            long recreate,
            long skip,
            long unchanged,
            int warnings,
            int statements) {}

    /**
     * @param foreignKeyDropStatements run first: keys of other tables that point to a table about to be recreated
     * @param foreignKeyStatements     run last, after the tables (and, in a migration, after the data)
     */
    public record SyncPlanDto(
            EndpointRef source,
            EndpointRef target,
            Instant generatedAt,
            PlanSummary summary,
            List<TablePlan> tables,
            List<String> foreignKeyDropStatements,
            List<String> foreignKeyStatements) {}

    public record StatementResult(String table, String sql, boolean success, String error, long durationMs) {}

    /** {@code skipped}: statements not run because an earlier statement of the same table failed. */
    public record ApplyResult(
            Long runId,
            RunStatus status,
            int executed,
            int failed,
            int skipped,
            long durationMs,
            List<StatementResult> statements) {}

    /** History entry; {@code statements} only in the single-run view. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SyncRunDto(
            Long id,
            String sourceConnectionName,
            DatabaseType sourceType,
            String sourceSchema,
            String targetConnectionName,
            DatabaseType targetType,
            String targetSchema,
            ApplyPhase phase,
            ExistingTableStrategy strategy,
            int tables,
            int executed,
            int failed,
            int skipped,
            RunStatus status,
            String startedBy,
            Instant startedAt,
            long durationMs,
            List<StatementResult> statements) {}
}
