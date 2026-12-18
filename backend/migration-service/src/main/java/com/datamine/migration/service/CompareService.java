package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.security.Permission;
import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;
import com.datamine.migration.batch.DataCompare;
import com.datamine.migration.batch.RunContext;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.CompareSample;
import com.datamine.migration.domain.CompareStatus;
import com.datamine.migration.domain.Comparison;
import com.datamine.migration.domain.ComparisonTable;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.dto.CompareDtos.ComparisonDetail;
import com.datamine.migration.dto.CompareDtos.ComparisonSummary;
import com.datamine.migration.dto.CompareDtos.ComparisonTableDto;
import com.datamine.migration.repository.ComparisonRepository;
import com.datamine.migration.repository.ComparisonTableRepository;
import com.datamine.migration.repository.MigrationRepository;

import jakarta.annotation.PreDestroy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Data compares started by hand: in the background, at most one at a time per migration and never while the
 * migration runs (the target must hold still). The tables are compared by {@link DataCompare}; a run with the
 * compare-after-run option compares as its last step instead. Sample keys and values are shown only to users who
 * may use the connections (CONNECTION_USE); others see the counts and the column names.
 */
@Service
public class CompareService {

    static final String INTERRUPTED = "The migration service stopped while this data compare was running";

    private final MigrationRepository migrations;
    private final ComparisonRepository comparisons;
    private final ComparisonTableRepository tables;
    private final DataCompare compare;
    private final ConnectionDirectory directory;
    private final RuleClient ruleClient;
    private final SpecJson json;
    private final MigrationLogger logger;
    private final AuditLogger audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final Clock clock;
    private final ExecutorService workers;
    private final Map<Long, AtomicBoolean> stops = new ConcurrentHashMap<>();

    public CompareService(
            MigrationRepository migrations,
            ComparisonRepository comparisons,
            ComparisonTableRepository tables,
            DataCompare compare,
            ConnectionDirectory directory,
            RuleClient ruleClient,
            SpecJson json,
            MigrationLogger logger,
            AuditLogger audit,
            MigrationProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.migrations = migrations;
        this.comparisons = comparisons;
        this.tables = tables;
        this.compare = compare;
        this.directory = directory;
        this.ruleClient = ruleClient;
        this.json = json;
        this.logger = logger;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
        AtomicInteger n = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(Math.max(1, properties.compareThreads()), r -> {
            Thread t = new Thread(r, "compare-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    // ------------------------------------------------------------------ control

    /** Starts a compare of every table of the migration; the credentials are fetched for the signed-in user. */
    public ComparisonDetail start(Long migrationId) {
        Migration m = readOnly.execute(s -> find(migrationId));
        checkIdle(m);
        ConnectionCredentials source = RunContexts.credentials(directory, m.getSourceConnectionId());
        ConnectionCredentials target = RunContexts.credentials(directory, m.getTargetConnectionId());
        RuleClient.Rules rules = ruleClient.fetch();
        String user = CurrentUser.username();
        Comparison c;
        RunContext ctx;
        synchronized (this) { // two clicks at once start one compare
            ctx = readOnly.execute(s -> {
                Migration fresh = find(migrationId);
                checkIdle(fresh);
                return RunContexts.of(fresh, source, target, rules, RunTrigger.MANUAL, user, json);
            });
            if (ctx.tables().isEmpty()) throw ApiException.conflict("This migration has no tables to compare");
            c = compare.begin(ctx, false, user);
        }
        AtomicBoolean stop = new AtomicBoolean();
        stops.put(c.getId(), stop);
        try {
            workers.execute(() -> {
                try {
                    compare.run(ctx, c.getId(), stop::get);
                } finally {
                    stops.remove(c.getId());
                }
            });
        } catch (RejectedExecutionException e) {
            stops.remove(c.getId());
            end(c.getId(), CompareStatus.FAILED, "The migration service is shutting down");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The migration service is shutting down");
        }
        audit.success("MIGRATION_COMPARE", m.getName(), ctx.tables().size() + " tables");
        return detail(migrationId, c.getId(), true);
    }

    /** Asks a compare started by hand to stop after its current batch of rows. */
    public ComparisonDetail stop(Long migrationId, Long comparisonId) {
        Comparison c = readOnly.execute(s -> find(migrationId, comparisonId));
        if (c.getStatus() != CompareStatus.RUNNING) {
            throw ApiException.conflict("This data compare is not running (it is " + c.getStatus() + ")");
        }
        if (c.isAfterRun()) {
            throw ApiException.conflict(
                    "This data compare is part of run " + c.getRun() + "; stop the migration to stop it");
        }
        String user = CurrentUser.username();
        comparisons.stopRequested(comparisonId, user);
        AtomicBoolean flag = stops.get(comparisonId);
        if (flag != null) flag.set(true);
        else end(comparisonId, CompareStatus.STOPPED, null); // no worker of this service has it any more
        logger.warn(migrationId, null, "Data compare stop requested by " + user);
        audit.success("MIGRATION_COMPARE_STOP", migrationName(migrationId), "comparison " + comparisonId);
        return detail(migrationId, comparisonId, true);
    }

    /** A compare of this migration is running (then the migration cannot start, and the other way round). */
    public boolean running(Long migrationId) {
        return comparisons.existsByMigrationIdAndStatus(migrationId, CompareStatus.RUNNING);
    }

    /** The migration is being deleted: its compares go with it (inside the caller's transaction). */
    void deleteForMigration(Long migrationId) {
        tables.deleteByMigration(migrationId);
        comparisons.deleteByMigration(migrationId);
    }

    /** After a restart of the service: compares that were running can no longer finish. */
    int recover() {
        List<Comparison> running = comparisons.findByStatus(CompareStatus.RUNNING);
        for (Comparison c : running) end(c.getId(), CompareStatus.FAILED, INTERRUPTED);
        return running.size();
    }

    /** Ends a compare no worker is running: its unfinished tables end with it. */
    private void end(Long comparisonId, CompareStatus status, String message) {
        tx.executeWithoutResult(s -> {
            Instant now = clock.instant();
            List<ComparisonTable> rows = tables.findByComparisonIdOrderByPosition(comparisonId);
            for (ComparisonTable t : rows) {
                if (t.getStatus().isFinished()) continue;
                t.finish(
                        status,
                        now,
                        t.getColumnsJson(),
                        t.getSamplesJson(),
                        status == CompareStatus.STOPPED ? "Not compared: stopped" : "Not finished: " + message);
                tables.save(t);
            }
            Comparison c = comparisons.findById(comparisonId).orElse(null);
            if (c == null || c.getStatus() != CompareStatus.RUNNING) return;
            c.finish(status, now, message, rows);
            comparisons.save(c);
        });
    }

    private void checkIdle(Migration m) {
        if (m.getStatus().isActive()) {
            throw ApiException.conflict(
                    "Wait until the run has finished: the target changes while the migration is " + m.getStatus());
        }
        if (running(m.getId())) throw ApiException.conflict("A data compare of this migration is already running");
    }

    // ------------------------------------------------------------------ reading

    public PageResponse<ComparisonSummary> list(Long migrationId, Integer page, Integer size) {
        return readOnly.execute(s -> {
            find(migrationId);
            Page<Comparison> found = comparisons.findByMigrationIdOrderByIdDesc(
                    migrationId, PageResponse.request(page, size, Sort.unsorted()));
            List<Long> ids = found.getContent().stream().map(Comparison::getId).toList();
            Map<Long, List<ComparisonTable>> byComparison = ids.isEmpty()
                    ? Map.of()
                    : tables.findByComparisonIdInOrderByPosition(ids).stream()
                            .collect(Collectors.groupingBy(ComparisonTable::getComparisonId));
            return PageResponse.of(found, c -> summary(c, byComparison.getOrDefault(c.getId(), List.of())));
        });
    }

    public ComparisonDetail get(Long migrationId, Long comparisonId) {
        return detail(migrationId, comparisonId, CurrentUser.has(Permission.CONNECTION_USE));
    }

    /** The newest compare of a migration, null when it has none. */
    public ComparisonSummary latest(Long migrationId) {
        return comparisons
                .findFirstByMigrationIdOrderByIdDesc(migrationId)
                .map(c -> summary(c, tables.findByComparisonIdOrderByPosition(c.getId())))
                .orElse(null);
    }

    private ComparisonDetail detail(Long migrationId, Long comparisonId, boolean withValues) {
        return readOnly.execute(s -> {
            Comparison c = find(migrationId, comparisonId);
            List<ComparisonTable> rows = tables.findByComparisonIdOrderByPosition(comparisonId);
            return new ComparisonDetail(
                    summary(c, rows),
                    rows.stream().map(t -> table(t, withValues)).toList(),
                    !withValues);
        });
    }

    /** Totals add up the tables, so a running compare shows what it found so far. */
    private ComparisonSummary summary(Comparison c, List<ComparisonTable> rows) {
        boolean running = c.getStatus() == CompareStatus.RUNNING;
        double progress = 100;
        if (running) {
            double done = rows.stream().mapToDouble(CompareService::fraction).sum();
            progress = rows.isEmpty() ? 0 : round(done * 100 / rows.size());
        }
        return new ComparisonSummary(
                c.getId(),
                c.getMigrationId(),
                c.getRun(),
                c.isAfterRun(),
                c.getStatus(),
                c.getStartedBy(),
                c.getStartedAt(),
                c.getEndedAt(),
                duration(c.getStartedAt(), c.getEndedAt()),
                c.getTableCount(),
                (int) rows.stream().filter(t -> t.getStatus().isFinished()).count(),
                count(rows, CompareStatus.EQUAL),
                count(rows, CompareStatus.DIFFERENT),
                count(rows, CompareStatus.FAILED),
                rows.stream().mapToLong(ComparisonTable::getRowsRead).sum(),
                rows.stream().mapToLong(ComparisonTable::getMatching).sum(),
                rows.stream().mapToLong(ComparisonTable::getMissing).sum(),
                rows.stream().mapToLong(ComparisonTable::getDifferent).sum(),
                rows.stream().mapToLong(ComparisonTable::getExtra).sum(),
                rows.stream().mapToLong(ComparisonTable::getSkipped).sum(),
                progress,
                c.getMessage());
    }

    private ComparisonTableDto table(ComparisonTable t, boolean withValues) {
        List<CompareSample> samples = json.samples(t.getSamplesJson());
        if (!withValues) {
            samples = samples.stream()
                    .map(s -> new CompareSample(
                            s.kind(),
                            null,
                            s.columns() == null
                                    ? List.of()
                                    : s.columns().stream()
                                            .map(d -> new CompareSample.Difference(d.column(), null, null))
                                            .toList()))
                    .toList();
        }
        return new ComparisonTableDto(
                t.getId(),
                t.getSourceTable(),
                t.getTargetTable(),
                t.getMethod(),
                t.getStatus(),
                t.getSourceRows(),
                t.getTargetRows(),
                t.getRowsRead(),
                t.getMatching(),
                t.getMissing(),
                t.getDifferent(),
                t.getExtra(),
                t.getSkipped(),
                round(fraction(t) * 100),
                json.counts(t.getColumnsJson()),
                samples,
                t.getMessage(),
                t.getStartedAt(),
                t.getEndedAt(),
                duration(t.getStartedAt(), t.getEndedAt()));
    }

    /** How far a table is: 1 when finished, its rows read so far while it runs. */
    private static double fraction(ComparisonTable t) {
        if (t.getStatus().isFinished()) return 1;
        if (t.getStatus() != CompareStatus.RUNNING || t.getSourceRows() <= 0) return 0;
        return Math.min(1, (double) t.getRowsRead() / t.getSourceRows());
    }

    private static int count(List<ComparisonTable> rows, CompareStatus status) {
        return (int) rows.stream().filter(t -> t.getStatus() == status).count();
    }

    private Long duration(Instant start, Instant end) {
        if (start == null) return null;
        return Duration.between(start, end == null ? clock.instant() : end).toMillis();
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private String migrationName(Long migrationId) {
        return migrations.findById(migrationId).map(Migration::getName).orElse(String.valueOf(migrationId));
    }

    private Migration find(Long migrationId) {
        return migrations.findById(migrationId).orElseThrow(() -> ApiException.notFound("Migration", migrationId));
    }

    private Comparison find(Long migrationId, Long comparisonId) {
        find(migrationId);
        return comparisons
                .findByIdAndMigrationId(comparisonId, migrationId)
                .orElseThrow(() -> ApiException.notFound("Data compare", comparisonId));
    }
}
