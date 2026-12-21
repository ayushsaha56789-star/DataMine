package com.datamine.migration.batch;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.migration.config.MigrationMetrics;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.domain.Validation;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.TableTaskRepository;
import com.datamine.migration.service.MigrationLogger;
import com.datamine.migration.service.Notifier;
import com.datamine.migration.service.RunHistory;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/** Keeps the migration's status in step with its Spring Batch job and writes the summary to log and audit. */
final class MigrationJobListener implements JobExecutionListener {

    private final RunContext ctx;
    private final MigrationRepository migrations;
    private final TableTaskRepository tables;
    private final MigrationLogger logger;
    private final AuditLogger audit;
    private final RunHistory history;
    private final Notifier notifier;
    private final Clock clock;
    private final MeterRegistry meters;

    MigrationJobListener(
            RunContext ctx,
            MigrationRepository migrations,
            TableTaskRepository tables,
            MigrationLogger logger,
            AuditLogger audit,
            RunHistory history,
            Notifier notifier,
            Clock clock,
            MeterRegistry meters) {
        this.ctx = ctx;
        this.migrations = migrations;
        this.tables = tables;
        this.logger = logger;
        this.audit = audit;
        this.history = history;
        this.notifier = notifier;
        this.clock = clock;
        this.meters = meters;
    }

    @Override
    public void beforeJob(JobExecution execution) {
        migrations.markRunning(ctx.migrationId(), execution.getId(), clock.instant());
        int parallel = Math.min(ctx.options().getParallelism(), ctx.tables().size());
        logger.info(
                ctx.migrationId(),
                null,
                ctx.attempt() == 1
                        ? "Run " + ctx.run() + " started by "
                                + (ctx.trigger() == RunTrigger.SCHEDULE
                                        ? "its schedule, as " + ctx.startedBy()
                                        : ctx.startedBy())
                                + ": "
                                + ctx.tables().size() + " tables, " + parallel + " at a time"
                        : "Run " + ctx.run() + " resumed by " + ctx.startedBy() + " (attempt " + ctx.attempt()
                                + "): finished tables are kept, the others continue where they stopped");
    }

    @Override
    public void afterJob(JobExecution execution) {
        long id = ctx.migrationId();
        Instant now = clock.instant();
        List<TableTask> current = tables.findByMigration(id);
        Migration migration = migrations.findById(id).orElse(null);
        BatchStatus batch = execution.getStatus();

        MigrationStatus status;
        String error = null;
        if (batch == BatchStatus.COMPLETED) {
            boolean warnings = (migration != null && migration.getWarnings() > 0)
                    || current.stream()
                            .anyMatch(t -> t.getRowsSkipped() > 0 || t.getValidation() == Validation.MISMATCH);
            status = warnings ? MigrationStatus.COMPLETED_WITH_WARNINGS : MigrationStatus.COMPLETED;
        } else if (batch == BatchStatus.STOPPED || batch == BatchStatus.STOPPING) {
            status = MigrationStatus.STOPPED;
        } else {
            status = MigrationStatus.FAILED;
            error = current.stream()
                    .filter(t -> t.getStatus() == TableStatus.FAILED && t.getErrorMessage() != null)
                    .findFirst()
                    .map(t -> "Table " + t.getSourceTable() + ": " + t.getErrorMessage())
                    .orElseGet(() -> execution.getAllFailureExceptions().isEmpty()
                            ? "The migration did not finish"
                            : ConnectionTester.describe(
                                    execution.getAllFailureExceptions().getFirst()));
            if (error.length() > 1900) error = error.substring(0, 1900) + "…";
        }
        TableStatus leftover = status == MigrationStatus.STOPPED ? TableStatus.STOPPED : TableStatus.FAILED;
        tables.finishRunning(id, leftover, now, status == MigrationStatus.STOPPED ? null : error);
        migrations.finish(id, status, now, error);
        long attemptMs = execution.getStartTime() == null
                ? 0
                : Duration.between(execution.getStartTime(), LocalDateTime.now())
                        .toMillis();
        history.ended(id, ctx.run(), status, now, attemptMs, error, migration == null ? 0 : migration.getWarnings());
        // for Prometheus: an alert on failed runs (docker/observability/prometheus/alerts.yml)
        MigrationMetrics.runs(meters, status, ctx.trigger()).increment();
        notifier.runEnded(id, ctx.run(), status);

        long rows = current.stream().mapToLong(TableTask::getRowsWritten).sum();
        long skipped = current.stream().mapToLong(TableTask::getRowsSkipped).sum();
        long done = current.stream()
                .filter(t -> t.getStatus() == TableStatus.COMPLETED)
                .count();
        String took = execution.getStartTime() == null
                ? ""
                : String.format(
                        Locale.ROOT,
                        " in %.1f s",
                        Duration.between(execution.getStartTime(), LocalDateTime.now())
                                        .toMillis()
                                / 1000.0);
        String summary = status + took + ": " + done + "/" + current.size() + " tables, " + rows + " rows written"
                + (skipped == 0 ? "" : ", " + skipped + " skipped") + (error == null ? "" : ". " + error);
        switch (status) {
            case COMPLETED -> logger.info(id, null, "Finished " + summary);
            case FAILED -> logger.error(id, null, "Finished " + summary);
            default -> logger.warn(id, null, "Finished " + summary);
        }
        audit.record(
                ctx.startedBy(),
                "MIGRATION_FINISH",
                ctx.name(),
                summary,
                status == MigrationStatus.FAILED ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS);
    }
}
