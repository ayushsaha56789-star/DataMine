package com.datamine.migration.dto;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.ddl.NameCase;
import com.datamine.dialect.transform.ColumnMappingSpec;
import com.datamine.dialect.transform.ComputedColumnSpec;
import com.datamine.dialect.transform.TransformType;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.LogLevel;
import com.datamine.migration.domain.MigrationOptions;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunOutcome;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.ScheduleKind;
import com.datamine.migration.domain.ScheduleResult;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.Validation;
import com.datamine.migration.dto.CompareDtos.ComparisonSummary;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Request and response bodies of {@code /api/migrations}. */
public final class MigrationDtos {

    private MigrationDtos() {}

    /** Every field may be left out; the defaults are shown in {@link #toOptions()}. */
    public record MigrationOptionsDto(
            @Min(value = 10, message = "Use 10 to 50000") @Max(value = 50000, message = "Use 10 to 50000")
            Integer chunkSize,

            @Min(value = 10, message = "Use 10 to 100000") @Max(value = 100000, message = "Use 10 to 100000")
            Integer fetchSize,

            @Min(value = 1, message = "Use 1 to 16") @Max(value = 16, message = "Use 1 to 16")
            Integer parallelism,

            LoadMode loadMode,
            Boolean createMissingTables,
            NameCase nameCase,
            Boolean includeIndexes,
            Boolean applyForeignKeys,
            Boolean resetIdentity,
            Boolean validateRowCounts,

            @Min(value = 0, message = "Use 0 to 1000000") @Max(value = 1_000_000, message = "Use 0 to 1000000")
            Long maxErrorRows,

            /* After every run, compare the copied rows with the source (default off). */
            Boolean compareAfterRun) {

        public MigrationOptions toOptions() {
            return new MigrationOptions(
                    chunkSize == null ? 1000 : chunkSize,
                    fetchSize == null ? 2000 : fetchSize,
                    parallelism == null ? 4 : parallelism,
                    loadMode == null ? LoadMode.TRUNCATE_INSERT : loadMode,
                    !Boolean.FALSE.equals(createMissingTables),
                    nameCase == null ? NameCase.TARGET_DEFAULT : nameCase,
                    !Boolean.FALSE.equals(includeIndexes),
                    !Boolean.FALSE.equals(applyForeignKeys),
                    !Boolean.FALSE.equals(resetIdentity),
                    !Boolean.FALSE.equals(validateRowCounts),
                    maxErrorRows == null ? 0 : maxErrorRows,
                    Boolean.TRUE.equals(compareAfterRun));
        }

        public static MigrationOptionsDto from(MigrationOptions o) {
            return new MigrationOptionsDto(
                    o.getChunkSize(),
                    o.getFetchSize(),
                    o.getParallelism(),
                    o.getLoadMode(),
                    o.isCreateMissingTables(),
                    o.getNameCase(),
                    o.isIncludeIndexes(),
                    o.isApplyForeignKeys(),
                    o.isResetIdentity(),
                    o.isValidateRowCounts(),
                    o.getMaxErrorRows(),
                    o.isCompareAfterRun());
        }
    }

    /**
     * One table to copy. {@code targetTable} null = derived with the name-case rule. {@code whereClause} is a
     * filter run on the source as written (no {@code ;} or comments). {@code rowLimit} copies the first N rows by
     * primary key. Columns not listed in {@code columns} are copied as they are.
     */
    public record TableSpec(
            @NotBlank(message = "Choose a source table") @Size(max = 128)
            String sourceTable,

            @Size(max = 128, message = "Use at most 128 characters")
            String targetTable,

            @Size(max = 4000, message = "Use at most 4000 characters")
            String whereClause,

            @Min(value = 1, message = "Use 1 or more") Long rowLimit,
            List<ColumnMappingSpec> columns,
            List<ComputedColumnSpec> computedColumns,

            /*
             * Copy only rows whose value in this source column (a number, date or timestamp that grows, such as
             * an ID or a change time) is above where the last completed copy stopped. Needs the load mode APPEND
             * or UPSERT, and no row limit.
             */
            @Size(max = 128, message = "Use at most 128 characters")
            String incrementalColumn) {}

    public record MigrationRequest(
            @NotBlank(message = "Give the migration a name") @Size(max = 100, message = "Use at most 100 characters")
            String name,

            @Size(max = 1000, message = "Use at most 1000 characters")
            String description,

            @NotBlank(message = "Choose the source connection")
            String sourceConnectionId,

            @NotBlank(message = "Choose the source schema") @Size(max = 128)
            String sourceSchema,

            @NotBlank(message = "Choose the target connection")
            String targetConnectionId,

            @NotBlank(message = "Choose the target schema") @Size(max = 128)
            String targetSchema,

            @Size(max = 2000, message = "Use at most 2000 tables per migration")
            List<@Valid TableSpec> tables,

            @Valid MigrationOptionsDto options,
            Boolean startNow) {}

    public record MigrationSummary(
            Long id,
            String name,
            MigrationStatus status,
            DatabaseType sourceType,
            String sourceConnectionName,
            String sourceSchema,
            DatabaseType targetType,
            String targetConnectionName,
            String targetSchema,
            int tableCount,
            int tablesCompleted,
            long rowsTotal,
            long rowsWritten,
            double progress,
            int attempt,
            String createdBy,
            Instant createdAt,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            Instant nextRunAt) {}

    /** {@code columns} and {@code computedColumns} are returned as they were saved (only the fields that were set). */
    public record TableTaskDto(
            Long id,
            String sourceTable,
            String targetTable,
            String whereClause,
            Long rowLimit,
            JsonNode columns,
            JsonNode computedColumns,
            String incrementalColumn,
            String lastMark,
            String windowFrom,
            String windowTo,
            TableStatus status,
            long rowsTotal,
            long rowsRead,
            long rowsWritten,
            long rowsSkipped,
            long rowsInserted,
            long rowsUpdated,
            double progress,
            Double rowsPerSecond,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            String errorMessage,
            Validation validation,
            Long targetRowCount) {}

    /** {@link MigrationSummary} plus the settings, every table and the newest data compare (null: none). */
    public record MigrationDetail(
            Long id,
            String name,
            MigrationStatus status,
            DatabaseType sourceType,
            String sourceConnectionName,
            String sourceSchema,
            DatabaseType targetType,
            String targetConnectionName,
            String targetSchema,
            int tableCount,
            int tablesCompleted,
            long rowsTotal,
            long rowsWritten,
            double progress,
            int attempt,
            String createdBy,
            Instant createdAt,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            String description,
            String sourceConnectionId,
            String targetConnectionId,
            MigrationOptionsDto options,
            int run,
            String startedBy,
            long rowsRead,
            long rowsSkipped,
            long rowsUpdated,
            Double rowsPerSecond,
            int warnings,
            String errorMessage,
            List<TableTaskDto> tables,
            ScheduleDto schedule,
            boolean watching,
            int watchers,
            ComparisonSummary comparison) {}

    /**
     * A schedule as the user writes it. {@code kind} decides which fields count: HOURLY ({@code everyHours} 1, 2, 3,
     * 4, 6, 8 or 12 and {@code minute}), DAILY and WEEKDAYS ({@code time} HH:mm), WEEKLY ({@code time} and
     * {@code days} such as MON, THU), MONTHLY ({@code time} and {@code dayOfMonth} 1 to 28, or -1 for the last day),
     * CRON ({@code cron}: five fields, minute hour day month weekday, or six with seconds first). {@code timeZone}
     * is a name such as Europe/Berlin (default UTC).
     */
    public record ScheduleRequest(
            Boolean enabled,
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            List<String> days,
            Integer dayOfMonth,
            String cron,
            String timeZone) {}

    /** A saved schedule; {@code nextRuns} are the next five times in its zone (ISO, with offset). */
    public record ScheduleDto(
            boolean enabled,
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            List<String> days,
            Integer dayOfMonth,
            String cron,
            String expression,
            String timeZone,
            String description,
            String owner,
            Instant nextRunAt,
            List<String> nextRuns,
            Instant lastRunAt,
            ScheduleResult lastResult,
            String lastMessage,
            String pausedReason,
            String updatedBy,
            Instant updatedAt) {}

    public record SchedulePreview(String expression, String description, String timeZone, List<String> nextRuns) {}

    /** A line of the schedules page. */
    public record ScheduleItem(
            Long migrationId,
            String migrationName,
            MigrationStatus status,
            DatabaseType sourceType,
            String sourceConnectionName,
            DatabaseType targetType,
            String targetConnectionName,
            ScheduleDto schedule) {}

    /** A line of a migration's run history ({@code run} is null for a schedule time without a run). */
    public record RunDto(
            Long id,
            Integer run,
            int attempts,
            RunTrigger trigger,
            String startedBy,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            RunOutcome outcome,
            long rowsRead,
            long rowsWritten,
            long rowsInserted,
            long rowsUpdated,
            long rowsSkipped,
            int tables,
            int tablesCompleted,
            int warnings,
            String message,
            String traceId) {}

    public record LogDto(Long id, Instant timestamp, LogLevel level, String table, String message) {}

    public record DayRows(LocalDate date, long rows, long jobs) {}

    public record StatsDto(
            long total,
            long running,
            long completed,
            long failed,
            long stopped,
            long rowsMigrated,
            double successRate,
            List<DayRows> rowsPerDay,
            Map<DatabaseType, Long> byTargetType,
            List<MigrationSummary> recent) {}

    public record TransformTypeDto(
            String type,
            String label,
            String category,
            String description,
            String outputType,
            List<TransformType.Param> params) {}

    /**
     * @param targetType engine whose DDL types and name case the preview shows; null = portable types
     */
    public record PreviewRequest(
            @NotBlank(message = "Choose the source connection")
            String sourceConnectionId,

            @NotBlank(message = "Choose the source schema") String sourceSchema,
            DatabaseType targetType,
            @NotNull(message = "Choose a table") @Valid TableSpec table,
            Integer limit) {}

    public record PreviewColumn(
            String target, String source, boolean computed, List<String> transforms, String targetType) {}

    /** {@code after} is null and {@code error} explains why when a transform fails for the row. */
    public record PreviewRow(Map<String, Object> before, Map<String, Object> after, String error) {}

    public record PreviewResponse(
            String sourceTable, String targetTable, List<PreviewColumn> columns, List<PreviewRow> rows) {}

    /** What one request does to several migrations. */
    public enum BulkAction {
        /** A fresh run of each, as {@code POST /{id}/start} (a draft's first run). */
        START,
        /** A failed or stopped run continues where it left off, as {@code POST /{id}/restart}. */
        RESUME,
        STOP,
        DELETE
    }

    public record BulkRequest(
            @NotNull(message = "Choose start, resume, stop or delete")
            BulkAction action,

            @NotNull(message = "Choose the migrations")
            @Size(min = 1, max = 100, message = "Choose 1 to 100 migrations")
            List<@NotNull(message = "Choose the migrations") Long> ids) {}

    /**
     * @param name null when there is no migration with this id
     * @param status its status afterwards; null once deleted, or when there is no such migration
     * @param message why it was not changed: what its own endpoint would have answered
     */
    public record BulkItem(Long id, String name, boolean ok, MigrationStatus status, String message) {}

    /** One result per migration, in the order asked (each id once). */
    public record BulkResult(BulkAction action, int succeeded, int failed, List<BulkItem> results) {}
}
