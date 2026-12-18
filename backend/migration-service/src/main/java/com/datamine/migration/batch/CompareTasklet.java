package com.datamine.migration.batch;

import com.datamine.migration.domain.CompareStatus;
import com.datamine.migration.domain.Comparison;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.repository.MigrationRepository;

import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;

import java.util.function.BooleanSupplier;

/**
 * Last step of a run when the migration compares after every run: the copied tables are compared with the source
 * ({@link DataCompare}). Differences, or a compare that fails, are a warning (the run completes with warnings); a
 * stop of the run also stops the compare.
 */
final class CompareTasklet implements Tasklet {

    private final RunContext ctx;
    private final DataCompare compare;
    private final MigrationRepository migrations;

    CompareTasklet(RunContext ctx, DataCompare compare, MigrationRepository migrations) {
        this.ctx = ctx;
        this.compare = compare;
        this.migrations = migrations;
    }

    @Override
    public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
        Comparison started = compare.begin(ctx, true, ctx.startedBy());
        Comparison done = compare.run(ctx, started.getId(), new StopRequested());
        CompareStatus status = done == null ? CompareStatus.FAILED : done.getStatus();
        if (status == CompareStatus.DIFFERENT || status == CompareStatus.FAILED) {
            migrations.addWarnings(ctx.migrationId(), 1);
        }
        return RepeatStatus.FINISHED;
    }

    /** True once someone asked the run to stop (its migration is STOPPING), looked up at most every 2 seconds. */
    private final class StopRequested implements BooleanSupplier {

        private static final long INTERVAL_MS = 2000;
        private long checked;
        private boolean stopping;

        @Override
        public boolean getAsBoolean() {
            long now = System.currentTimeMillis();
            if (!stopping && now - checked >= INTERVAL_MS) {
                checked = now;
                stopping = migrations
                        .statusOf(ctx.migrationId())
                        .map(s -> s == MigrationStatus.STOPPING)
                        .orElse(true);
            }
            return stopping;
        }
    }
}
