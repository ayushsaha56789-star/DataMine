package com.datamine.migration.batch;

import com.datamine.common.audit.AuditLogger;
import com.datamine.dialect.transform.TransformException;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.TableTaskRepository;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.MigrationLogger;
import com.datamine.migration.service.Notifier;
import com.datamine.migration.service.RunHistory;
import com.datamine.migration.service.SpecJson;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.FlowBuilder;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.flow.Flow;
import org.springframework.batch.core.job.flow.support.SimpleFlow;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.ChunkOrientedStepBuilder;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.util.List;

/**
 * Builds the Spring Batch job of one migration run:
 *
 * <pre>
 *   prepare ──▶ [ table 1 | table 2 | ... ]  (parallel, at most "parallelism" at a time) ──▶ finalize ──▶ compare
 * </pre>
 *
 * The compare step is there when the migration compares its data after every run.
 *
 * Each table is a chunk-oriented step (reader → transform processor → writer). The job is identified by
 * (migrationId, run): launching it again with the same parameters resumes a failed or stopped run, where Spring
 * Batch skips the finished steps and the unfinished ones continue from their saved position.
 */
@Component
public class MigrationJobFactory {

    public static final String JOB_NAME = "migration";
    private static final int LARGE_COLUMN_CHUNK = 100;

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final JdbcSessions sessions;
    private final MigrationRepository migrations;
    private final TableTaskRepository tables;
    private final MigrationLogger logger;
    private final SpecJson json;
    private final AuditLogger audit;
    private final MigrationProperties properties;
    private final RunHistory history;
    private final Notifier notifier;
    private final DataCompare compare;
    private final Clock clock;
    private final ObservationRegistry observations;
    private final MeterRegistry meters;

    public MigrationJobFactory(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            JdbcSessions sessions,
            MigrationRepository migrations,
            TableTaskRepository tables,
            MigrationLogger logger,
            SpecJson json,
            AuditLogger audit,
            RunHistory history,
            Notifier notifier,
            DataCompare compare,
            MigrationProperties properties,
            Clock clock,
            ObservationRegistry observations,
            MeterRegistry meters) {
        this.jobRepository = jobRepository;
        this.transactionManager = transactionManager;
        this.sessions = sessions;
        this.migrations = migrations;
        this.tables = tables;
        this.logger = logger;
        this.json = json;
        this.audit = audit;
        this.history = history;
        this.notifier = notifier;
        this.compare = compare;
        this.properties = properties;
        this.clock = clock;
        this.observations = observations;
        this.meters = meters;
    }

    public static JobParameters parameters(long migrationId, int run) {
        return new JobParametersBuilder()
                .addLong("migrationId", migrationId)
                .addLong("run", (long) run)
                .toJobParameters();
    }

    public Job build(RunContext ctx) {
        // Spring Batch's spans for the job and each step, children of the run's trace
        Step prepare = new StepBuilder("prepare", jobRepository)
                .observationRegistry(observations)
                .tasklet(
                        new PrepareTasklet(ctx, sessions, tables, migrations, json, logger, properties),
                        transactionManager)
                .build();
        Step finish = new StepBuilder("finalize", jobRepository)
                .observationRegistry(observations)
                .tasklet(
                        new FinalizeTasklet(ctx, sessions, tables, migrations, json, logger, properties),
                        transactionManager)
                .build();

        List<Flow> tableFlows = ctx.tables().stream()
                .map(task -> (Flow) new FlowBuilder<SimpleFlow>("table-flow-" + task.id())
                        .start(tableStep(ctx, task))
                        .build())
                .toList();
        SimpleAsyncTaskExecutor parallel = new SimpleAsyncTaskExecutor("migration-" + ctx.migrationId() + "-table-");
        parallel.setConcurrencyLimit(Math.max(1, ctx.options().getParallelism()));
        parallel.setTaskDecorator(new ContextPropagatingTaskDecorator());
        Flow copy = new FlowBuilder<SimpleFlow>("tables")
                .split(parallel)
                .add(tableFlows.toArray(Flow[]::new))
                .build();

        FlowBuilder<SimpleFlow> steps =
                new FlowBuilder<SimpleFlow>("main").start(prepare).next(copy).next(finish);
        if (ctx.options().isCompareAfterRun()) {
            steps.next(new StepBuilder("compare", jobRepository)
                    .observationRegistry(observations)
                    .tasklet(new CompareTasklet(ctx, compare, migrations), transactionManager)
                    .build());
        }
        Flow main = steps.build();
        return new JobBuilder(JOB_NAME, jobRepository)
                .observationRegistry(observations)
                .listener(new MigrationJobListener(
                        ctx, migrations, tables, logger, audit, history, notifier, clock, meters))
                .start(main)
                .end()
                .build();
    }

    private Step tableStep(RunContext ctx, TaskSnapshot task) {
        int chunk = ctx.options().getChunkSize();
        if (task.largeColumns()) chunk = Math.min(chunk, LARGE_COLUMN_CHUNK);
        TableCopy copy = new TableCopy(ctx, task, sessions, tables, logger, properties, clock, meters);
        ChunkOrientedStepBuilder<Object[], Object[]> step = new StepBuilder("table-" + task.id(), jobRepository)
                .<Object[], Object[]>chunk(chunk)
                .reader(copy.reader())
                .processor(copy.processor())
                .writer(copy.writer())
                .transactionManager(transactionManager)
                .observationRegistry(observations)
                .listener(copy);
        long maxErrors = ctx.options().getMaxErrorRows();
        if (maxErrors > 0) {
            step.faultTolerant()
                    .skip(TransformException.class, RowWriteException.class)
                    .skipLimit(maxErrors)
                    .skipListener(copy.skipListener());
        }
        return step.build();
    }
}
