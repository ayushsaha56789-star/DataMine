package com.datamine.migration.service;

import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.TableTaskRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * After the service was stopped (or crashed) while migrations were running, their jobs can no longer finish.
 * They are marked failed (or stopped, when a stop was requested) so they can be resumed with restart; data compares
 * that were running are marked failed. Also starts the run history of migrations from before it existed (their latest
 * run).
 */
@Component
public class StartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);
    static final String MESSAGE =
            "The migration service stopped while this migration was running. Use restart to continue where it stopped.";

    private final MigrationRepository migrations;
    private final TableTaskRepository tables;
    private final JobRepository jobRepository;
    private final JobOperator jobOperator;
    private final MigrationLogger logger;
    private final RunHistory history;
    private final Notifier notifier;
    private final CompareService compares;
    private final Clock clock;

    public StartupRecovery(
            MigrationRepository migrations,
            TableTaskRepository tables,
            JobRepository jobRepository,
            JobOperator jobOperator,
            MigrationLogger logger,
            RunHistory history,
            Notifier notifier,
            CompareService compares,
            Clock clock) {
        this.migrations = migrations;
        this.tables = tables;
        this.jobRepository = jobRepository;
        this.jobOperator = jobOperator;
        this.logger = logger;
        this.history = history;
        this.notifier = notifier;
        this.compares = compares;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (Migration m : migrations.findByStatusIn(MigrationStatus.ACTIVE)) {
            if (m.getJobExecutionId() != null) {
                try {
                    JobExecution execution = jobRepository.getJobExecution(m.getJobExecutionId());
                    if (execution != null && execution.isRunning()) jobOperator.recover(execution);
                } catch (RuntimeException e) {
                    log.warn("Could not mark job execution {} as failed: {}", m.getJobExecutionId(), e.toString());
                }
            }
            boolean stopRequested = m.getStatus() == MigrationStatus.STOPPING;
            Instant now = clock.instant();
            tables.finishRunning(
                    m.getId(),
                    stopRequested ? TableStatus.STOPPED : TableStatus.FAILED,
                    now,
                    stopRequested ? null : MESSAGE);
            migrations.finish(
                    m.getId(),
                    stopRequested ? MigrationStatus.STOPPED : MigrationStatus.FAILED,
                    now,
                    stopRequested ? null : MESSAGE);
            logger.warn(m.getId(), null, stopRequested ? "Stopped while the service was down" : MESSAGE);
            history.ended(
                    m.getId(),
                    m.getRun(),
                    stopRequested ? MigrationStatus.STOPPED : MigrationStatus.FAILED,
                    now,
                    0,
                    stopRequested ? null : MESSAGE,
                    m.getWarnings());
            notifier.runEnded(m.getId(), m.getRun(), stopRequested ? MigrationStatus.STOPPED : MigrationStatus.FAILED);
        }
        try {
            int ended = compares.recover();
            if (ended > 0)
                log.info("{} data compare(s) that were running when the service stopped marked failed", ended);
        } catch (RuntimeException e) {
            log.warn("Data compares that were running were not marked failed: {}", e.toString());
        }
        try {
            int added = history.backfill(migrations.findAll());
            if (added > 0) log.info("Run history started for {} migration(s) with their latest run", added);
        } catch (RuntimeException e) {
            log.warn("Run history of earlier runs not recorded: {}", e.toString());
        }
    }
}
