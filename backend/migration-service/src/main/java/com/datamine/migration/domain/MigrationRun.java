package com.datamine.migration.domain;

import com.datamine.common.observability.TraceIds;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;

/**
 * One line of a migration's run history: a run with its trigger, times and totals, or a time its schedule came due
 * without a run ({@link RunOutcome#SKIPPED}, {@link RunOutcome#NOT_STARTED}). A resumed run stays one line: its
 * attempts are counted and its running time adds up.
 */
@Entity
@Table(name = "migration_run", indexes = @Index(name = "ix_run_migration", columnList = "migrationId, startedAt"))
public class MigrationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long migrationId;

    /** The migration's run number; null for a schedule time without a run. */
    @Column(name = "run_number")
    private Integer run;

    @Column(name = "attempt_count", nullable = false)
    @ColumnDefault("1")
    private int attempts = 1;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private RunTrigger trigger;

    @Column(length = 100)
    private String startedBy;

    @Column(nullable = false)
    private Instant startedAt;

    private Instant endedAt;

    /** Running time over all attempts (the pauses between a failure and its restart do not count). */
    @Column(nullable = false)
    @ColumnDefault("0")
    private long activeMs;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private RunOutcome outcome;

    private long rowsRead;
    private long rowsWritten;
    private long rowsUpdated;
    private long rowsSkipped;
    private int tableCount;
    private int tablesCompleted;
    private int warnings;

    @Column(length = 2000)
    private String message;

    /** Who asked the run to stop; null unless someone did. */
    @Column(length = 100)
    private String stoppedBy;

    /** The trace of the run's latest attempt (the click or the schedule that started it), or null. */
    @Column(length = 32)
    private String traceId;

    protected MigrationRun() {}

    private MigrationRun(Long migrationId, Integer run, RunTrigger trigger, String startedBy, Instant startedAt) {
        this.migrationId = migrationId;
        this.run = run;
        this.trigger = trigger;
        this.startedBy = startedBy;
        this.startedAt = startedAt;
    }

    /** A run that has just begun. */
    public static MigrationRun begun(
            Long migrationId, int run, RunTrigger trigger, String startedBy, Instant at, int tableCount) {
        MigrationRun r = new MigrationRun(migrationId, run, trigger, startedBy, at);
        r.outcome = RunOutcome.RUNNING;
        r.tableCount = tableCount;
        r.traceId = TraceIds.current();
        return r;
    }

    /** A time the schedule came due without a run. */
    public static MigrationRun withoutRun(
            Long migrationId, RunOutcome outcome, String owner, Instant at, String message) {
        MigrationRun r = new MigrationRun(migrationId, null, RunTrigger.SCHEDULE, owner, at);
        r.outcome = outcome;
        r.endedAt = at;
        r.message = cut(message);
        r.traceId = TraceIds.current();
        return r;
    }

    /** A run recorded after the fact (runs from before the history existed). */
    public static MigrationRun recorded(
            Long migrationId, int run, int attempts, String startedBy, Instant startedAt, Instant endedAt) {
        MigrationRun r = new MigrationRun(migrationId, run, RunTrigger.MANUAL, startedBy, startedAt);
        r.attempts = Math.max(1, attempts);
        r.endedAt = endedAt;
        r.activeMs = startedAt != null && endedAt != null
                ? Math.max(0, Duration.between(startedAt, endedAt).toMillis())
                : 0;
        return r;
    }

    /** The run is resumed: one more attempt, running again. */
    public void resumed(int attempt) {
        attempts = Math.max(attempts, attempt);
        outcome = RunOutcome.RUNNING;
        String trace = TraceIds.current();
        if (trace != null) traceId = trace;
        endedAt = null;
        message = null;
        stoppedBy = null;
    }

    public void stopRequested(String by) {
        this.stoppedBy = by;
    }

    /** An attempt ended; its running time adds up. */
    public void ended(RunOutcome outcome, Instant at, long attemptMs, String message) {
        this.outcome = outcome;
        this.endedAt = at;
        this.activeMs += Math.max(0, attemptMs);
        this.message = cut(
                message == null && outcome == RunOutcome.STOPPED && stoppedBy != null
                        ? "Stopped by " + stoppedBy
                        : message);
    }

    public void totals(long read, long written, long updated, long skipped, int tables, int completed, int warnings) {
        this.rowsRead = read;
        this.rowsWritten = written;
        this.rowsUpdated = updated;
        this.rowsSkipped = skipped;
        this.tableCount = tables;
        this.tablesCompleted = completed;
        this.warnings = warnings;
    }

    private static String cut(String message) {
        return message == null || message.length() <= 1990 ? message : message.substring(0, 1990) + "…";
    }

    public Long getId() {
        return id;
    }

    public Long getMigrationId() {
        return migrationId;
    }

    public Integer getRun() {
        return run;
    }

    public int getAttempts() {
        return attempts;
    }

    public RunTrigger getTrigger() {
        return trigger;
    }

    public String getStartedBy() {
        return startedBy;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public long getActiveMs() {
        return activeMs;
    }

    public RunOutcome getOutcome() {
        return outcome;
    }

    public long getRowsRead() {
        return rowsRead;
    }

    public long getRowsWritten() {
        return rowsWritten;
    }

    public long getRowsUpdated() {
        return rowsUpdated;
    }

    public long getRowsSkipped() {
        return rowsSkipped;
    }

    public int getTableCount() {
        return tableCount;
    }

    public int getTablesCompleted() {
        return tablesCompleted;
    }

    public int getWarnings() {
        return warnings;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getStoppedBy() {
        return stoppedBy;
    }

    public String getMessage() {
        return message;
    }
}
