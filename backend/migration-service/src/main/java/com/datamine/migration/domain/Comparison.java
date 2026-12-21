package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/**
 * A data compare of a migration: its source rows, after the migration's transforms, checked against the target
 * rows with the same keys. Started by a person, or by a run whose migration compares after every run
 * ({@code afterRun}). Its tables are {@link ComparisonTable}s; the totals here add them up when it ends.
 */
@Entity
@Table(name = "comparison", indexes = @Index(name = "ix_comparison_migration", columnList = "migrationId, id"))
public class Comparison {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long migrationId;

    /** The migration's run the target was left by (0: never run). */
    @Column(name = "run_number", nullable = false)
    private int run;

    /** Part of a run (the option to compare after every run), not started by hand. */
    private boolean afterRun;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private CompareStatus status;

    @Column(length = 100)
    private String startedBy;

    @Column(nullable = false)
    private Instant startedAt;

    private Instant endedAt;

    private int tableCount;
    private int tablesEqual;
    private int tablesDifferent;
    private int tablesFailed;
    private long rowsCompared;
    private long rowsMatching;
    private long rowsMissing;
    private long rowsDifferent;
    private long rowsExtra;
    private long rowsSkipped;

    @Column(length = 2000)
    private String message;

    @Column(length = 100)
    private String stoppedBy;

    protected Comparison() {}

    public static Comparison started(
            Long migrationId, int run, boolean afterRun, String startedBy, Instant at, int tableCount) {
        Comparison c = new Comparison();
        c.migrationId = migrationId;
        c.run = run;
        c.afterRun = afterRun;
        c.startedBy = startedBy;
        c.startedAt = at;
        c.status = CompareStatus.RUNNING;
        c.tableCount = tableCount;
        return c;
    }

    public void stopRequested(String by) {
        this.stoppedBy = by;
    }

    /** The end: totals from its tables. */
    public void finish(CompareStatus status, Instant at, String message, List<ComparisonTable> tables) {
        this.status = status;
        this.endedAt = at;
        this.message = cut(
                message == null && status == CompareStatus.STOPPED && stoppedBy != null
                        ? "Stopped by " + stoppedBy
                        : message);
        tablesEqual = (int) tables.stream()
                .filter(t -> t.getStatus() == CompareStatus.EQUAL)
                .count();
        tablesDifferent = (int) tables.stream()
                .filter(t -> t.getStatus() == CompareStatus.DIFFERENT)
                .count();
        tablesFailed = (int) tables.stream()
                .filter(t -> t.getStatus() == CompareStatus.FAILED)
                .count();
        rowsCompared = tables.stream().mapToLong(ComparisonTable::getRowsRead).sum();
        rowsMatching = tables.stream().mapToLong(ComparisonTable::getMatching).sum();
        rowsMissing = tables.stream().mapToLong(ComparisonTable::getMissing).sum();
        rowsDifferent = tables.stream().mapToLong(ComparisonTable::getDifferent).sum();
        rowsExtra = tables.stream().mapToLong(ComparisonTable::getExtra).sum();
        rowsSkipped = tables.stream().mapToLong(ComparisonTable::getSkipped).sum();
    }

    private static String cut(String s) {
        return s == null || s.length() <= 2000 ? s : s.substring(0, 1999) + "…";
    }

    public Long getId() {
        return id;
    }

    public Long getMigrationId() {
        return migrationId;
    }

    public int getRun() {
        return run;
    }

    public boolean isAfterRun() {
        return afterRun;
    }

    public CompareStatus getStatus() {
        return status;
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

    public int getTableCount() {
        return tableCount;
    }

    public int getTablesEqual() {
        return tablesEqual;
    }

    public int getTablesDifferent() {
        return tablesDifferent;
    }

    public int getTablesFailed() {
        return tablesFailed;
    }

    public long getRowsCompared() {
        return rowsCompared;
    }

    public long getRowsMatching() {
        return rowsMatching;
    }

    public long getRowsMissing() {
        return rowsMissing;
    }

    public long getRowsDifferent() {
        return rowsDifferent;
    }

    public long getRowsExtra() {
        return rowsExtra;
    }

    public long getRowsSkipped() {
        return rowsSkipped;
    }

    public String getMessage() {
        return message;
    }

    public String getStoppedBy() {
        return stoppedBy;
    }
}
