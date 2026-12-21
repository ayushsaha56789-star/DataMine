package com.datamine.migration.batch;

import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.CompareMethod;
import com.datamine.migration.domain.CompareStatus;
import com.datamine.migration.domain.Comparison;
import com.datamine.migration.domain.ComparisonTable;
import com.datamine.migration.repository.ComparisonRepository;
import com.datamine.migration.repository.ComparisonTableRepository;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.MigrationLogger;
import com.datamine.migration.service.SpecJson;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Runs a data compare of a migration: its tables one after the other ({@link TableComparer}), with progress and
 * results recorded in the comparison's rows and the migration's log. Every write commits on its own, so progress
 * shows while a run's compare step is still in its step transaction.
 */
@Component
public class DataCompare {

    /** Comparisons kept per migration; older ones are deleted when a new one starts. */
    public static final int KEEP = 20;

    private static final Logger log = LoggerFactory.getLogger(DataCompare.class);
    private static final long PROGRESS_INTERVAL_MS = 500;

    private final JdbcSessions sessions;
    private final ComparisonRepository comparisons;
    private final ComparisonTableRepository tables;
    private final MigrationLogger logger;
    private final SpecJson json;
    private final MigrationProperties properties;
    private final TransactionTemplate write;
    private final Clock clock;
    private final MeterRegistry meters;

    public DataCompare(
            JdbcSessions sessions,
            ComparisonRepository comparisons,
            ComparisonTableRepository tables,
            MigrationLogger logger,
            SpecJson json,
            MigrationProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock,
            MeterRegistry meters) {
        this.sessions = sessions;
        this.comparisons = comparisons;
        this.tables = tables;
        this.logger = logger;
        this.json = json;
        this.properties = properties;
        this.write = new TransactionTemplate(transactionManager);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
        this.meters = meters;
    }

    /** A new comparison of the context's tables, running; the oldest beyond {@link #KEEP} are deleted. */
    public Comparison begin(RunContext ctx, boolean afterRun, String by) {
        return write.execute(s -> {
            Comparison c = comparisons.save(Comparison.started(
                    ctx.migrationId(),
                    ctx.run(),
                    afterRun,
                    by,
                    clock.instant(),
                    ctx.tables().size()));
            for (int i = 0; i < ctx.tables().size(); i++) {
                TaskSnapshot task = ctx.tables().get(i);
                tables.save(new ComparisonTable(c.getId(), i, task.sourceTable(), task.targetTable()));
            }
            List<Long> ids = comparisons.idsNewestFirst(ctx.migrationId());
            if (ids.size() > KEEP) {
                List<Long> old = List.copyOf(ids.subList(KEEP, ids.size()));
                tables.deleteByComparisons(old);
                comparisons.deleteByIds(old);
            }
            return c;
        });
    }

    /**
     * Compares every table of a comparison {@link #begin} created and records the result. Does not throw: a table
     * that cannot be compared is FAILED, and so is the comparison.
     *
     * @param stop asked between batches of rows; true ends the comparison as STOPPED
     */
    public Comparison run(RunContext ctx, long comparisonId, BooleanSupplier stop) {
        long id = ctx.migrationId();
        Instant start = clock.instant();
        boolean stopped = false;
        String failure = null;
        Comparison begun = comparisons.findById(comparisonId).orElse(null);
        String who = begun == null || begun.isAfterRun()
                ? " after the run"
                : begun.getStartedBy() == null ? "" : " by " + begun.getStartedBy();
        int n = ctx.tables().size();
        quietly(() -> logger.info(
                id,
                null,
                "Data compare started" + who + ": " + n + (n == 1 ? " table" : " tables")
                        + ", source rows (after the column settings) against the target rows with the same key"));
        try {
            for (ComparisonTable row : tables.findByComparisonIdOrderByPosition(comparisonId)) {
                TaskSnapshot task = ctx.tables().get(row.getPosition());
                if (stopped || stop.getAsBoolean()) {
                    stopped = true;
                    row.finish(CompareStatus.STOPPED, clock.instant(), null, null, "Not compared: stopped");
                    write.executeWithoutResult(s -> tables.save(row));
                    continue;
                }
                stopped = compareTable(ctx, task, row, stop);
            }
        } catch (RuntimeException e) {
            failure = "The data compare did not finish: " + ConnectionTester.describe(e);
            log.warn("Data compare {} of migration {} did not finish", comparisonId, id, e);
        }
        try {
            boolean wasStopped = stopped;
            String error = failure;
            Comparison done = write.execute(s -> {
                List<ComparisonTable> rows = tables.findByComparisonIdOrderByPosition(comparisonId);
                CompareStatus status;
                if (wasStopped) status = CompareStatus.STOPPED;
                else if (error != null || rows.stream().anyMatch(t -> t.getStatus() == CompareStatus.FAILED))
                    status = CompareStatus.FAILED;
                else if (rows.stream().anyMatch(t -> t.getStatus() == CompareStatus.DIFFERENT))
                    status = CompareStatus.DIFFERENT;
                else status = CompareStatus.EQUAL;
                Comparison c = comparisons.findById(comparisonId).orElseThrow();
                c.finish(status, clock.instant(), error, rows);
                return comparisons.save(c);
            });
            summarize(id, done, start);
            count(done);
            return done;
        } catch (RuntimeException e) {
            log.warn("Data compare {} of migration {} could not be recorded", comparisonId, id, e);
            return comparisons.findById(comparisonId).orElse(null);
        }
    }

    /** For Prometheus: compares by outcome, and the rows they found missing, different or extra on the target. */
    private void count(Comparison done) {
        Counter.builder("datamine.compares")
                .description("Data compares that ended, by outcome")
                .tag("outcome", done.getStatus().name().toLowerCase(Locale.ROOT))
                .register(meters)
                .increment();
        long differences = done.getRowsMissing() + done.getRowsDifferent() + done.getRowsExtra();
        Counter.builder("datamine.compare.differences")
                .description("Rows data compares found missing, different or extra on the target")
                .register(meters)
                .increment(differences);
    }

    /** @return true when stopped */
    private boolean compareTable(RunContext ctx, TaskSnapshot task, ComparisonTable row, BooleanSupplier stop) {
        long id = ctx.migrationId();
        row.running(clock.instant());
        write.executeWithoutResult(s -> tables.save(row));
        Progress progress = new Progress(row, stop);
        TableComparer.Result result;
        try {
            result = new TableComparer(ctx, task, sessions, properties.queryTimeoutSeconds()).compare(progress);
        } catch (SQLException e) {
            result = TableComparer.Result.failed(ConnectionTester.describe(e));
        } catch (RuntimeException e) {
            result = TableComparer.Result.failed(
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        row.counts(
                result.read(),
                result.matching(),
                result.missing(),
                result.different(),
                result.extra(),
                result.skipped());
        row.finish(
                result.status(),
                clock.instant(),
                result.columns().isEmpty() ? null : json.write(result.columns()),
                result.samples().isEmpty() ? null : json.write(result.samples()),
                result.message());
        write.executeWithoutResult(s -> tables.save(row));
        TableComparer.Result r = result;
        quietly(() -> {
            String line = describe(r, row);
            switch (r.status()) {
                case EQUAL -> logger.info(id, task.sourceTable(), line);
                default -> logger.warn(id, task.sourceTable(), line);
            }
        });
        return result.status() == CompareStatus.STOPPED;
    }

    /** The log line of a compared table. */
    private static String describe(TableComparer.Result r, ComparisonTable row) {
        String note = r.message() == null ? "" : ". " + r.message();
        if (r.status() == CompareStatus.FAILED) return "Data compare failed: " + r.message();
        if (r.status() == CompareStatus.STOPPED) return "Data compare stopped after " + rows(r.read());
        if (r.method() == CompareMethod.COUNT) {
            return r.status() == CompareStatus.EQUAL
                    ? "Data compare: " + rows(row.getSourceRows()) + " on both sides" + note
                    : "Data compare: the source has " + rows(row.getSourceRows()) + ", the target "
                            + row.getTargetRows() + note;
        }
        if (r.status() == CompareStatus.EQUAL) {
            if (r.matching() == 0) return "Data compare: no rows on either side" + note;
            return (r.matching() == 1
                            ? "Data compare: the one row matches the source"
                            : "Data compare: all " + r.matching() + " rows match the source")
                    + note;
        }
        List<String> parts = new ArrayList<>();
        if (r.missing() > 0) parts.add(r.missing() + " missing on the target");
        if (r.different() > 0) {
            parts.add(r.different() + " different ("
                    + r.columns().entrySet().stream()
                            .map(Map.Entry::getKey)
                            .limit(5)
                            .collect(Collectors.joining(", "))
                    + (r.columns().size() > 5 ? ", …" : "")
                    + ")");
        }
        if (r.extra() > 0) parts.add(r.extra() + " extra on the target");
        return "Data compare: " + rows(r.matching()) + (r.matching() == 1 ? " matches, " : " match, ")
                + String.join(", ", parts) + note;
    }

    /** "1 row", "2 rows". */
    private static String rows(long n) {
        return n + (n == 1 ? " row" : " rows");
    }

    private void summarize(long id, Comparison c, Instant start) {
        double seconds = Duration.between(start, clock.instant()).toMillis() / 1000.0;
        String took = String.format(Locale.ROOT, " in %.1f s", seconds);
        String counts =
                c.getTablesEqual() + " of " + c.getTableCount() + (c.getTableCount() == 1 ? " table" : " tables")
                        + " equal"
                        + (c.getTablesDifferent() == 0 ? "" : ", " + c.getTablesDifferent() + " different")
                        + (c.getTablesFailed() == 0 ? "" : ", " + c.getTablesFailed() + " not compared (failed)");
        quietly(() -> {
            switch (c.getStatus()) {
                case EQUAL -> logger.info(id, null, "Data compare finished" + took + ": " + counts);
                case DIFFERENT ->
                    logger.warn(
                            id,
                            null,
                            "Data compare finished" + took + ": " + counts + " (" + rows(c.getRowsMissing())
                                    + " missing, " + c.getRowsDifferent() + " different, " + c.getRowsExtra()
                                    + " extra)");
                case STOPPED ->
                    logger.warn(
                            id,
                            null,
                            "Data compare stopped" + (c.getStoppedBy() == null ? "" : " by " + c.getStoppedBy())
                                    + " after" + took.substring(" in".length()));
                default ->
                    logger.warn(
                            id,
                            null,
                            "Data compare failed" + took + ": " + (c.getMessage() == null ? counts : c.getMessage()));
            }
        });
    }

    /** Log lines commit on their own (a run's compare step is inside its step transaction). */
    private void quietly(Runnable logging) {
        try {
            write.executeWithoutResult(s -> logging.run());
        } catch (RuntimeException e) {
            log.warn("Could not store a data compare log line: {}", e.toString());
        }
    }

    /** Records a table's start and progress (at most every half second). */
    private final class Progress implements TableComparer.Listener {

        private final ComparisonTable row;
        private final BooleanSupplier stop;
        private long saved;

        Progress(ComparisonTable row, BooleanSupplier stop) {
            this.row = row;
            this.stop = stop;
        }

        @Override
        public void started(CompareMethod method, long sourceRows, long targetRows) {
            row.started(method, sourceRows, targetRows);
            write.executeWithoutResult(s -> tables.save(row));
        }

        @Override
        public void progress(long read, long matching, long missing, long different, long skipped) {
            long now = System.currentTimeMillis();
            if (now - saved < PROGRESS_INTERVAL_MS) return;
            saved = now;
            write.executeWithoutResult(s -> tables.progress(row.getId(), read, matching, missing, different, skipped));
        }

        @Override
        public boolean stopRequested() {
            return stop.getAsBoolean();
        }
    }
}
