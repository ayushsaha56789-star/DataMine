package com.datamine.common.retention;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.ApiException;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import javax.sql.DataSource;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Removes records older than their setting allows ({@link RetentionRule}), after writing them to an archive
 * ({@link Archive}). Runs each night at {@code datamine.retention.at}, ten minutes after the service starts (a
 * computer that is off at night still gets clean-ups), and when an administrator asks.
 *
 * <p>Rows go in batches, each in its own transaction: the batch is written to the archive and flushed, then removed,
 * then committed. A failure stops that rule and is reported; what was committed stays removed and archived, and
 * the rest waits for the next clean-up. One clean-up runs at a time.
 */
public class Retention implements SmartLifecycle {

    static final int BATCH = 500;
    /** Parents with children go in smaller batches: each may have many. */
    static final int BATCH_WITH_CHILDREN = 100;

    static final Duration AFTER_START = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(Retention.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final DataSource dataSource;
    private final List<RetentionRule> rules;
    private final RetentionSettings settings;
    private final String service;
    private final Supplier<AuditLogger> audit;
    private final Clock clock;
    private final ReentrantLock running = new ReentrantLock();

    private volatile RetentionRun last;
    private volatile Instant next;
    private ScheduledExecutorService timer;
    private volatile MeterRegistry meters;

    public Retention(
            DataSource dataSource,
            List<RetentionRule> rules,
            RetentionSettings settings,
            String service,
            Supplier<AuditLogger> audit,
            Clock clock) {
        this.dataSource = dataSource;
        this.rules = List.copyOf(rules);
        this.settings = settings;
        this.service = service;
        this.audit = audit;
        this.clock = clock;
    }

    /** Counts what the clean-ups remove, for Prometheus ({@code datamine_retention_removed_total}). */
    public Retention countedIn(MeterRegistry meters) {
        this.meters = meters;
        return this;
    }

    public RetentionSettings settings() {
        return settings;
    }

    /**
     * One clean-up of every rule, now.
     *
     * @param trigger {@code schedule}, {@code start} or {@code admin}
     * @param by      who asked, or null for DataMine itself
     */
    public RetentionRun run(String trigger, String by) {
        if (!running.tryLock()) {
            throw ApiException.conflict("A clean-up is running already in " + service + "; it ends by itself.");
        }
        try {
            Instant started = clock.instant();
            String stamp = STAMP.format(LocalDateTime.ofInstant(started, settings.zone()));
            List<RuleResult> results = new ArrayList<>();
            for (RetentionRule rule : rules) results.add(clean(rule, started, stamp));
            RetentionRun run = new RetentionRun(started, clock.instant(), trigger, by, results);
            last = run;
            report(run);
            return run;
        } finally {
            running.unlock();
        }
    }

    public RetentionStatus status() {
        List<RetentionStatus.Rule> list = rules.stream()
                .map(r -> {
                    Keep keep = settings.keep(r.name());
                    return new RetentionStatus.Rule(
                            r.name(),
                            r.label(),
                            RetentionSettings.setting(r.name()),
                            keep.text(),
                            keep.forever() ? null : keep.duration().toSeconds());
                })
                .toList();
        return new RetentionStatus(
                service,
                settings.at() == null ? null : settings.at().toString(),
                settings.zone().getId(),
                next,
                settings.archive(),
                settings.archive() ? settings.archiveDir().resolve(service).toString() : null,
                running.isLocked(),
                list,
                last);
    }

    private RuleResult clean(RetentionRule rule, Instant now, String stamp) {
        Keep keep = settings.keep(rule.name());
        if (keep.forever()) {
            return new RuleResult(rule.name(), rule.label(), keep.text(), null, 0, Map.of(), null, null);
        }
        Instant cutoff = now.minus(keep.duration());
        Map<String, Long> removed = new LinkedHashMap<>();
        Archive archive = settings.archive()
                ? new Archive(settings.archiveDir().resolve(service).resolve(rule.name() + "-" + stamp + ".jsonl.gz"))
                : null;
        String error = null;
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                for (Rows rows : rule.rows()) remove(c, rows, cutoff, archive, removed);
            } finally {
                // nothing is open after a commit; this undoes a batch that failed half-way
                c.rollback();
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException | RuntimeException e) {
            error = message(e);
            log.warn("The clean-up of {} in {} stopped: {}", rule.name(), service, error, e);
        } finally {
            if (archive != null) {
                try {
                    archive.close();
                } catch (UncheckedIOException e) {
                    if (error == null) error = message(e);
                }
            }
        }
        long total = removed.values().stream().mapToLong(Long::longValue).sum();
        MeterRegistry registry = meters;
        if (registry != null) {
            Counter.builder("datamine.retention.removed")
                    .description("Records the clean-ups archived and removed, by rule")
                    .tag("rule", rule.name())
                    .register(registry)
                    .increment(total);
        }
        String file = archive != null && archive.rows() > 0
                ? settings.archiveDir()
                        .resolve(service)
                        .relativize(archive.file())
                        .toString()
                : null;
        return new RuleResult(rule.name(), rule.label(), keep.text(), cutoff, total, removed, file, error);
    }

    private void remove(Connection c, Rows rows, Instant cutoff, Archive archive, Map<String, Long> removed)
            throws SQLException {
        int batch = rows.children().isEmpty() ? BATCH : BATCH_WITH_CHILDREN;
        String select = "select * from " + rows.table() + " where " + rows.where() + " order by "
                + String.join(", ", rows.key()) + " fetch first " + batch + " rows only";
        while (true) {
            List<Map<String, Object>> found = new ArrayList<>();
            List<List<Object>> keys = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select)) {
                bindCutoff(ps, rows, cutoff);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (archive != null) found.add(row(rs));
                        else found.add(Map.of());
                        List<Object> key = new ArrayList<>(rows.key().size());
                        for (String column : rows.key()) key.add(rs.getObject(column));
                        keys.add(key);
                    }
                }
            }
            if (keys.isEmpty()) return;
            Map<String, Long> counts = new LinkedHashMap<>();
            if (!rows.children().isEmpty()) {
                List<Object> ids = keys.stream().map(k -> k.get(0)).toList();
                for (Rows.Child child : rows.children()) removeChildren(c, child, ids, archive, counts);
            }
            if (archive != null) {
                for (Map<String, Object> row : found) archive.write(rows.table(), row);
            }
            int deleted = delete(c, rows, keys);
            if (archive != null) archive.flush();
            c.commit();
            counts.merge(name(rows.table()), (long) deleted, Long::sum);
            counts.forEach((table, n) -> removed.merge(table, n, Long::sum));
            if (deleted == 0) throw new IllegalStateException(rows.table() + ": the rows found could not be removed");
            if (keys.size() < batch) return;
        }
    }

    private void removeChildren(
            Connection c, Rows.Child child, List<Object> parents, Archive archive, Map<String, Long> counts)
            throws SQLException {
        String in = placeholders(parents.size());
        List<Object> own = new ArrayList<>();
        if (archive != null || !child.children().isEmpty()) {
            String select = "select * from " + child.table() + " where " + child.parentColumn() + " in (" + in + ")";
            try (PreparedStatement ps = c.prepareStatement(select)) {
                bind(ps, parents);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (!child.children().isEmpty()) own.add(rs.getObject(child.key()));
                        if (archive != null) archive.write(child.table(), row(rs));
                    }
                }
            }
        }
        // the rows that refer to these go first
        for (int from = 0; from < own.size(); from += BATCH) {
            List<Object> part = own.subList(from, Math.min(own.size(), from + BATCH));
            for (Rows.Child grandchild : child.children()) removeChildren(c, grandchild, part, archive, counts);
        }
        String delete = "delete from " + child.table() + " where " + child.parentColumn() + " in (" + in + ")";
        try (PreparedStatement ps = c.prepareStatement(delete)) {
            bind(ps, parents);
            counts.merge(name(child.table()), (long) ps.executeUpdate(), Long::sum);
        }
    }

    private static int delete(Connection c, Rows rows, List<List<Object>> keys) throws SQLException {
        if (rows.key().size() == 1) {
            String sql = "delete from " + rows.table() + " where " + rows.key().get(0) + " in ("
                    + placeholders(keys.size()) + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                bind(ps, keys.stream().map(k -> k.get(0)).toList());
                return ps.executeUpdate();
            }
        }
        String sql = "delete from " + rows.table() + " where "
                + rows.key().stream().map(k -> k + " = ?").collect(Collectors.joining(" and "));
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (List<Object> key : keys) {
                bind(ps, key);
                ps.addBatch();
            }
            int n = 0;
            for (int count : ps.executeBatch()) n += count >= 0 ? count : 1;
            return n;
        }
    }

    private void bindCutoff(PreparedStatement ps, Rows rows, Instant cutoff) throws SQLException {
        Object value = rows.localTime()
                ? LocalDateTime.ofInstant(cutoff, settings.zone())
                : OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC);
        int marks = (int) rows.where().chars().filter(ch -> ch == '?').count();
        for (int i = 1; i <= marks; i++) ps.setObject(i, value);
    }

    private static void bind(PreparedStatement ps, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) ps.setObject(i + 1, values.get(i));
    }

    private static String placeholders(int n) {
        return String.join(", ", Collections.nCopies(n, "?"));
    }

    private static Map<String, Object> row(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            row.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), Archive.value(rs.getObject(i)));
        }
        return row;
    }

    private static String name(String table) {
        return table.toLowerCase(Locale.ROOT);
    }

    private static String message(Exception e) {
        Throwable t = e;
        while (t.getCause() != null && t.getMessage() == null) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private void report(RetentionRun run) {
        List<RuleResult> worth = run.results().stream()
                .filter(r -> r.removed() > 0 || r.error() != null)
                .toList();
        if (worth.isEmpty()) {
            log.info("Clean-up ({}): nothing is older than its setting allows", run.trigger());
            return;
        }
        String details = worth.stream()
                .map(r -> r.rule() + ": " + r.removed() + " removed"
                        + (r.archive() == null ? "" : ", archived in " + r.archive())
                        + (r.error() == null ? "" : ", stopped: " + r.error()))
                .collect(Collectors.joining("; "));
        boolean failed = worth.stream().anyMatch(r -> r.error() != null);
        log.info("Clean-up ({}): {}", run.trigger(), details);
        AuditLogger logger = audit.get();
        if (logger == null) return;
        try {
            logger.record(
                    run.by(),
                    "RETENTION_CLEANUP",
                    service,
                    details,
                    failed ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS);
        } catch (RuntimeException e) {
            log.warn("Could not record the clean-up in the audit trail: {}", e.getMessage());
        }
    }

    /** The next time of day {@code at} after {@code now}, in the settings' zone. */
    Instant nextAt(Instant now) {
        ZonedDateTime today =
                now.atZone(settings.zone()).toLocalDate().atTime(settings.at()).atZone(settings.zone());
        ZonedDateTime time = today.toInstant().isAfter(now) ? today : today.plusDays(1);
        return time.toInstant();
    }

    private void quietly(String trigger) {
        try {
            run(trigger, null);
        } catch (RuntimeException e) {
            log.warn("Clean-up ({}) did not run: {}", trigger, e.getMessage());
        }
    }

    private void scheduleNext() {
        Instant at = nextAt(clock.instant());
        next = at;
        long delay = Math.max(0, Duration.between(clock.instant(), at).toMillis());
        timer.schedule(
                () -> {
                    quietly("schedule");
                    scheduleNext();
                },
                delay,
                TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void start() {
        if (settings.at() == null || timer != null) return;
        timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "datamine-retention");
            t.setDaemon(true);
            return t;
        });
        timer.schedule(() -> quietly("start"), AFTER_START.toMillis(), TimeUnit.MILLISECONDS);
        scheduleNext();
        log.info(
                "Clean-ups each day at {} ({}), the next at {}; kept: {}",
                settings.at(),
                settings.zone().getId(),
                next,
                rules.stream()
                        .map(r -> r.name() + " " + settings.keep(r.name()).text())
                        .collect(Collectors.joining(", ")));
    }

    @Override
    public synchronized void stop() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
        next = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return timer != null;
    }

    /** What one clean-up did. */
    public record RetentionRun(Instant started, Instant ended, String trigger, String by, List<RuleResult> results) {}

    /**
     * What one clean-up did for one rule.
     *
     * @param cutoff  records from before this time were removed (null when kept for ever)
     * @param removed how many rows, all tables together
     * @param tables  how many rows of each table
     * @param archive the archive's file, in the service's archive folder (null: nothing archived)
     * @param error   why it stopped, or null
     */
    public record RuleResult(
            String rule,
            String label,
            String keep,
            Instant cutoff,
            long removed,
            Map<String, Long> tables,
            String archive,
            String error) {

        public RuleResult {
            tables = Collections.unmodifiableMap(new HashMap<>(tables));
        }
    }
}
