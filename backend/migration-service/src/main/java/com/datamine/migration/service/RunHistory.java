package com.datamine.migration.service;

import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationRun;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunOutcome;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.repository.MigrationRunRepository;
import com.datamine.migration.repository.TableTaskRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Keeps the run history: a line when a run begins, updated when it is resumed and when an attempt ends, and a line
 * for every time a schedule came due without a run. History is a record, not a control: a failure to write it is
 * logged and never stops a run.
 */
@Component
public class RunHistory {

    private static final Logger log = LoggerFactory.getLogger(RunHistory.class);

    private final MigrationRunRepository runs;
    private final TableTaskRepository tables;
    private final TransactionTemplate tx;

    public RunHistory(
            MigrationRunRepository runs, TableTaskRepository tables, PlatformTransactionManager transactionManager) {
        this.runs = runs;
        this.tables = tables;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** A fresh run began (inside the caller's transaction, with the migration just moved to its new run). */
    public void begun(Migration m, RunTrigger trigger, Instant at) {
        runs.save(MigrationRun.begun(
                m.getId(),
                m.getRun(),
                trigger,
                m.getStartedBy(),
                at,
                m.getTables().size()));
    }

    /** The current run is resumed (inside the caller's transaction). */
    public void resumed(Migration m, Instant at) {
        MigrationRun run = runs.findFirstByMigrationIdAndRunOrderByIdDesc(m.getId(), m.getRun())
                .orElseGet(() -> runs.save(MigrationRun.begun(
                        m.getId(),
                        m.getRun(),
                        RunTrigger.MANUAL,
                        m.getStartedBy(),
                        at,
                        m.getTables().size())));
        run.resumed(m.getAttempt());
    }

    /** An attempt of the run ended with the migration's final status; the totals come from its tables. */
    public void ended(
            Long migrationId, int run, MigrationStatus status, Instant at, long attemptMs, String error, int warnings) {
        try {
            tx.executeWithoutResult(s -> {
                MigrationRun line = runs.findFirstByMigrationIdAndRunOrderByIdDesc(migrationId, run)
                        .orElse(null);
                if (line == null) return;
                line.ended(RunOutcome.of(status), at, attemptMs, error);
                fill(line, tables.findByMigration(migrationId), warnings);
            });
        } catch (RuntimeException e) {
            log.warn("Run history of migration {} run {} not updated: {}", migrationId, run, e.toString());
        }
    }

    /** Someone asked the current run to stop. */
    public void stopRequested(Long migrationId, int run, String by) {
        try {
            tx.executeWithoutResult(s -> runs.findFirstByMigrationIdAndRunOrderByIdDesc(migrationId, run)
                    .ifPresent(line -> line.stopRequested(by)));
        } catch (RuntimeException e) {
            log.warn("Run history of migration {} run {} not updated: {}", migrationId, run, e.toString());
        }
    }

    /** The history line of a run, if there is one. */
    public Optional<MigrationRun> line(Long migrationId, int run) {
        return tx.execute(s -> runs.findFirstByMigrationIdAndRunOrderByIdDesc(migrationId, run));
    }

    /** A schedule came due without a run (skipped, or not started with the reason). */
    public void withoutRun(Long migrationId, RunOutcome outcome, String owner, Instant at, String message) {
        try {
            tx.executeWithoutResult(s -> runs.save(MigrationRun.withoutRun(migrationId, outcome, owner, at, message)));
        } catch (RuntimeException e) {
            log.warn("Run history of migration {} not updated: {}", migrationId, e.toString());
        }
    }

    /**
     * Migrations run before the history existed (1.0) get their latest run as the first line, so their history
     * does not start empty. Runs once per migration: a migration that has any line is left alone.
     */
    public int backfill(List<Migration> migrations) {
        List<Migration> started = migrations.stream()
                .filter(m -> m.getRun() > 0 && m.getStartedAt() != null)
                .toList();
        if (started.isEmpty()) return 0;
        List<Long> known = runs.migrationsWithHistory(
                started.stream().map(Migration::getId).toList());
        int added = 0;
        for (Migration m : started) {
            if (known.contains(m.getId())) continue;
            Instant ended = m.getStatus().isActive() ? null : m.getEndedAt();
            MigrationRun line = MigrationRun.recorded(
                    m.getId(), m.getRun(), m.getAttempt(), m.getStartedBy(), m.getStartedAt(), ended);
            line.ended(
                    m.getStatus().isActive() ? RunOutcome.RUNNING : RunOutcome.of(m.getStatus()),
                    ended,
                    0,
                    m.getErrorMessage());
            fill(line, tables.findByMigration(m.getId()), m.getWarnings());
            runs.save(line);
            added++;
        }
        return added;
    }

    private static void fill(MigrationRun line, List<TableTask> current, int extraWarnings) {
        line.totals(
                current.stream().mapToLong(TableTask::getRowsRead).sum(),
                current.stream().mapToLong(TableTask::getRowsWritten).sum(),
                current.stream().mapToLong(TableTask::getRowsUpdated).sum(),
                current.stream().mapToLong(TableTask::getRowsSkipped).sum(),
                current.size(),
                (int) current.stream()
                        .filter(t -> t.getStatus() == TableStatus.COMPLETED)
                        .count(),
                extraWarnings);
    }
}
