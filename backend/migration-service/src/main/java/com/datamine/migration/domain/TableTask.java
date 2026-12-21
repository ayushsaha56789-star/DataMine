package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.Length;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * One table of a migration: its settings (target name, filter, row limit, column transforms as JSON, incremental
 * column) and the progress of the current run. Progress is written by the batch job with targeted updates.
 */
@Entity
@Table(name = "migration_table")
public class TableTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "migration_id")
    private Migration migration;

    @Column(name = "table_position")
    private int position;

    @Column(nullable = false, length = 128)
    private String sourceTable;

    /** Resolved when the migration is created (requested name or derived with the name-case rule). */
    @Column(nullable = false, length = 128)
    private String targetTable;

    @Column(length = 4000)
    private String whereClause;

    private Long rowLimit;

    /** {@code List<ColumnMappingSpec>} as JSON. */
    @Column(length = Length.LONG32)
    private String columnsJson;

    /** {@code List<ComputedColumnSpec>} as JSON. */
    @Column(length = Length.LONG32)
    private String computedJson;

    /** The source has large columns (CLOB/BLOB/JSON/XML): copied in smaller chunks. */
    private boolean largeColumns;

    /** Incremental copies: the source column whose value grows (an id, a last-modified time); null = full copies. */
    @Column(length = 128)
    private String incrementalColumn;

    /** Highest value of {@link #incrementalColumn} the last completed copy reached (text, see Watermarks). */
    @Column(length = 100)
    private String lastMark;

    /** This run's window: rows above {@code windowFrom} (null = from the start) up to {@code windowTo}. */
    @Column(length = 100)
    private String windowFrom;

    @Column(length = 100)
    private String windowTo;

    /** The window of this run has been fixed (by the prepare step); false = full copy or not prepared yet. */
    @ColumnDefault("false")
    @Column(nullable = false)
    private boolean windowed;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private TableStatus status = TableStatus.PENDING;

    private long rowsTotal;
    private long rowsRead;
    private long rowsWritten;
    private long rowsSkipped;

    /** Rows of {@link #rowsWritten} that updated an existing target row (UPSERT only); the others were inserted. */
    @ColumnDefault("0")
    @Column(nullable = false)
    private long rowsUpdated;

    /** rowsWritten when the current attempt started (for rows per second). */
    private long rowsAtStart;

    private Instant startedAt;
    private Instant endedAt;

    @Column(length = 2000)
    private String errorMessage;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 10)
    private Validation validation;

    private Long targetRowCount;

    /** Rows in the target table before this run wrote anything (0 after truncation). */
    private long targetCountBefore;

    /** This run created the target table, so it also adds its indexes and foreign keys. */
    private boolean createdTable;

    protected TableTask() {}

    public TableTask(
            String sourceTable,
            String targetTable,
            String whereClause,
            Long rowLimit,
            String columnsJson,
            String computedJson,
            boolean largeColumns,
            String incrementalColumn) {
        this.sourceTable = sourceTable;
        this.targetTable = targetTable;
        this.whereClause = whereClause;
        this.rowLimit = rowLimit;
        this.columnsJson = columnsJson;
        this.computedJson = computedJson;
        this.largeColumns = largeColumns;
        this.incrementalColumn = incrementalColumn;
    }

    void attach(Migration migration, int position) {
        this.migration = migration;
        this.position = position;
    }

    void reset() {
        status = TableStatus.PENDING;
        rowsTotal = rowsRead = rowsWritten = rowsSkipped = rowsAtStart = rowsUpdated = 0;
        windowFrom = windowTo = null;
        windowed = false;
        startedAt = endedAt = null;
        errorMessage = null;
        validation = null;
        targetRowCount = null;
        targetCountBefore = 0;
        createdTable = false;
    }

    void prepareResume() {
        if (status != TableStatus.COMPLETED) {
            status = TableStatus.PENDING;
            errorMessage = null;
            endedAt = null;
        }
    }

    /** The next copy starts from the beginning again. */
    public void resetMark() {
        lastMark = null;
    }

    public Long getId() {
        return id;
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

    public String getWhereClause() {
        return whereClause;
    }

    public Long getRowLimit() {
        return rowLimit;
    }

    public String getColumnsJson() {
        return columnsJson;
    }

    public String getComputedJson() {
        return computedJson;
    }

    public boolean isLargeColumns() {
        return largeColumns;
    }

    public String getIncrementalColumn() {
        return incrementalColumn;
    }

    public String getLastMark() {
        return lastMark;
    }

    public String getWindowFrom() {
        return windowFrom;
    }

    public String getWindowTo() {
        return windowTo;
    }

    public boolean isWindowed() {
        return windowed;
    }

    /** Rows written as new target rows: all of them, unless the load mode is UPSERT. */
    public long getRowsInserted() {
        return rowsWritten - rowsUpdated;
    }

    public long getRowsUpdated() {
        return rowsUpdated;
    }

    public TableStatus getStatus() {
        return status;
    }

    public long getRowsTotal() {
        return rowsTotal;
    }

    public long getRowsRead() {
        return rowsRead;
    }

    public long getRowsWritten() {
        return rowsWritten;
    }

    public long getRowsSkipped() {
        return rowsSkipped;
    }

    public long getRowsAtStart() {
        return rowsAtStart;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Validation getValidation() {
        return validation;
    }

    public Long getTargetRowCount() {
        return targetRowCount;
    }

    public long getTargetCountBefore() {
        return targetCountBefore;
    }

    public boolean isCreatedTable() {
        return createdTable;
    }
}
