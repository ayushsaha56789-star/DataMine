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
import org.hibernate.Length;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * One table of a {@link Comparison}: how many source rows match their target row, are missing on the target or
 * differ there, how many target rows have no source row (extra), which columns differ how often, and the first
 * rows found wrong.
 */
@Entity
@Table(name = "comparison_table", indexes = @Index(name = "ix_comparison_table", columnList = "comparisonId, position"))
public class ComparisonTable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long comparisonId;

    private int position;

    @Column(nullable = false, length = 128)
    private String sourceTable;

    @Column(nullable = false, length = 128)
    private String targetTable;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 10)
    private CompareMethod method;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private CompareStatus status;

    /** Rows the source has for this table (its filter and row limit applied). */
    private long sourceRows;

    private long targetRows;

    /** Source rows compared so far. */
    private long rowsRead;

    private long matching;
    private long missing;
    private long different;
    private long extra;

    /** Source rows the column transforms reject (the copy skips or fails them too). */
    private long skipped;

    /** Differences per target column, {@code {"price": 3}}. */
    @Column(length = Length.LONG32)
    private String columnsJson;

    /** {@code List<CompareSample>}: the first rows found wrong. */
    @Column(length = Length.LONG32)
    private String samplesJson;

    @Column(length = 2000)
    private String message;

    private Instant startedAt;
    private Instant endedAt;

    protected ComparisonTable() {}

    public ComparisonTable(Long comparisonId, int position, String sourceTable, String targetTable) {
        this.comparisonId = comparisonId;
        this.position = position;
        this.sourceTable = sourceTable;
        this.targetTable = targetTable;
        this.status = CompareStatus.PENDING;
    }

    public void running(Instant at) {
        this.status = CompareStatus.RUNNING;
        this.startedAt = at;
    }

    /** How the table is compared, and its rows on both sides (known before the first row is compared). */
    public void started(CompareMethod method, long sourceRows, long targetRows) {
        this.method = method;
        this.sourceRows = sourceRows;
        this.targetRows = targetRows;
    }

    public void counts(long rowsRead, long matching, long missing, long different, long extra, long skipped) {
        this.rowsRead = rowsRead;
        this.matching = matching;
        this.missing = missing;
        this.different = different;
        this.extra = extra;
        this.skipped = skipped;
    }

    public void finish(CompareStatus status, Instant at, String columnsJson, String samplesJson, String message) {
        this.status = status;
        this.endedAt = at;
        this.columnsJson = columnsJson;
        this.samplesJson = samplesJson;
        this.message = message == null || message.length() <= 2000 ? message : message.substring(0, 1999) + "…";
    }

    public Long getId() {
        return id;
    }

    public Long getComparisonId() {
        return comparisonId;
    }

    public int getPosition() {
        return position;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public CompareMethod getMethod() {
        return method;
    }

    public CompareStatus getStatus() {
        return status;
    }

    public long getSourceRows() {
        return sourceRows;
    }

    public long getTargetRows() {
        return targetRows;
    }

    public long getRowsRead() {
        return rowsRead;
    }

    public long getMatching() {
        return matching;
    }

    public long getMissing() {
        return missing;
    }

    public long getDifferent() {
        return different;
    }

    public long getExtra() {
        return extra;
    }

    public long getSkipped() {
        return skipped;
    }

    public String getColumnsJson() {
        return columnsJson;
    }

    public String getSamplesJson() {
        return samplesJson;
    }

    public String getMessage() {
        return message;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }
}
