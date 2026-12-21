package com.datamine.migration.domain;

import com.datamine.dialect.ddl.NameCase;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** How a migration copies data. */
@Embeddable
public class MigrationOptions {

    /** Rows written and committed together. */
    private int chunkSize;

    /** Rows the source driver fetches per round trip. */
    private int fetchSize;

    /** Tables copied at the same time. */
    private int parallelism;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private LoadMode loadMode;

    private boolean createMissingTables;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private NameCase nameCase;

    private boolean includeIndexes;
    private boolean applyForeignKeys;
    private boolean resetIdentity;
    private boolean validateRowCounts;

    /** Rows per table that may fail (and are skipped and logged) before the table fails. */
    private long maxErrorRows;

    /** After every run, compare the copied rows with the source (differences make the run "with warnings"). */
    @ColumnDefault("false")
    private boolean compareAfterRun;

    protected MigrationOptions() {}

    public MigrationOptions(
            int chunkSize,
            int fetchSize,
            int parallelism,
            LoadMode loadMode,
            boolean createMissingTables,
            NameCase nameCase,
            boolean includeIndexes,
            boolean applyForeignKeys,
            boolean resetIdentity,
            boolean validateRowCounts,
            long maxErrorRows,
            boolean compareAfterRun) {
        this.chunkSize = chunkSize;
        this.fetchSize = fetchSize;
        this.parallelism = parallelism;
        this.loadMode = loadMode;
        this.createMissingTables = createMissingTables;
        this.nameCase = nameCase;
        this.includeIndexes = includeIndexes;
        this.applyForeignKeys = applyForeignKeys;
        this.resetIdentity = resetIdentity;
        this.validateRowCounts = validateRowCounts;
        this.maxErrorRows = maxErrorRows;
        this.compareAfterRun = compareAfterRun;
    }

    public int getChunkSize() {
        return chunkSize;
    }

    public int getFetchSize() {
        return fetchSize;
    }

    public int getParallelism() {
        return parallelism;
    }

    public LoadMode getLoadMode() {
        return loadMode;
    }

    public boolean isCreateMissingTables() {
        return createMissingTables;
    }

    public NameCase getNameCase() {
        return nameCase;
    }

    public boolean isIncludeIndexes() {
        return includeIndexes;
    }

    public boolean isApplyForeignKeys() {
        return applyForeignKeys;
    }

    public boolean isResetIdentity() {
        return resetIdentity;
    }

    public boolean isValidateRowCounts() {
        return validateRowCounts;
    }

    public long getMaxErrorRows() {
        return maxErrorRows;
    }

    public boolean isCompareAfterRun() {
        return compareAfterRun;
    }
}
