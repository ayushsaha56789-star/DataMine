package com.datamine.migration.domain;

import com.datamine.dialect.DatabaseType;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import org.hibernate.Length;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A data migration: what to copy, how, and the state of its current run. A run is one Spring Batch job instance
 * ({@code run} counts fresh starts); {@code attempt} counts executions of the current run (resumes add one).
 * Connection names and types are copied so the list still reads well after a connection is renamed.
 */
@Entity
@Table(name = "migration", indexes = @Index(name = "ix_migration_created", columnList = "createdAt"))
public class Migration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 1000)
    private String description;

    @Column(nullable = false, length = 36)
    private String sourceConnectionId;

    @Column(nullable = false, length = 100)
    private String sourceConnectionName;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private DatabaseType sourceType;

    @Column(nullable = false, length = 128)
    private String sourceSchema;

    @Column(nullable = false, length = 36)
    private String targetConnectionId;

    @Column(nullable = false, length = 100)
    private String targetConnectionName;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private DatabaseType targetType;

    @Column(nullable = false, length = 128)
    private String targetSchema;

    @Embedded
    private MigrationOptions options;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private MigrationStatus status;

    @Column(name = "run_number")
    private int run;

    @Column(name = "attempt_number")
    private int attempt;

    private Long jobExecutionId;

    /** Problems in the finishing step (indexes, keys, identity) of the current run. */
    private int warnings;

    @Column(length = 2000)
    private String errorMessage;

    /**
     * Foreign keys of existing target tables removed for the load ({@code List<KeyStatement>} as JSON), added back
     * by the finishing step. Kept across runs until they are restored, so a failed run never loses them.
     */
    @Column(length = Length.LONG32)
    private String pendingKeysJson;

    @Column(nullable = false, length = 100)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(length = 100)
    private String startedBy;

    private Instant startedAt;
    private Instant endedAt;

    @OneToMany(mappedBy = "migration", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position")
    @BatchSize(size = 50)
    private List<TableTask> tables = new ArrayList<>();

    protected Migration() {}

    public Migration(
            String name,
            String description,
            String sourceConnectionId,
            String sourceConnectionName,
            DatabaseType sourceType,
            String sourceSchema,
            String targetConnectionId,
            String targetConnectionName,
            DatabaseType targetType,
            String targetSchema,
            MigrationOptions options,
            String createdBy,
            Instant createdAt) {
        this.name = name;
        this.description = description;
        this.sourceConnectionId = sourceConnectionId;
        this.sourceConnectionName = sourceConnectionName;
        this.sourceType = sourceType;
        this.sourceSchema = sourceSchema;
        this.targetConnectionId = targetConnectionId;
        this.targetConnectionName = targetConnectionName;
        this.targetType = targetType;
        this.targetSchema = targetSchema;
        this.options = options;
        this.status = MigrationStatus.DRAFT;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public TableTask addTable(TableTask table) {
        table.attach(this, tables.size());
        tables.add(table);
        return table;
    }

    /** A fresh run: everything starts from zero. */
    public void beginRun(String user) {
        run++;
        attempt = 1;
        prepareLaunch(user);
        startedAt = null;
        warnings = 0;
        tables.forEach(TableTask::reset);
    }

    /** Resume the current run: finished tables stay finished, the others continue where they stopped. */
    public void beginResume(String user) {
        attempt++;
        prepareLaunch(user);
        tables.forEach(TableTask::prepareResume);
    }

    private void prepareLaunch(String user) {
        status = MigrationStatus.QUEUED;
        startedBy = user;
        jobExecutionId = null;
        endedAt = null;
        errorMessage = null;
    }

    public void fail(String message, Instant at) {
        status = MigrationStatus.FAILED;
        errorMessage = message;
        endedAt = at;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getSourceConnectionId() {
        return sourceConnectionId;
    }

    public String getSourceConnectionName() {
        return sourceConnectionName;
    }

    public DatabaseType getSourceType() {
        return sourceType;
    }

    public String getSourceSchema() {
        return sourceSchema;
    }

    public String getTargetConnectionId() {
        return targetConnectionId;
    }

    public String getTargetConnectionName() {
        return targetConnectionName;
    }

    public DatabaseType getTargetType() {
        return targetType;
    }

    public String getTargetSchema() {
        return targetSchema;
    }

    public MigrationOptions getOptions() {
        return options;
    }

    public MigrationStatus getStatus() {
        return status;
    }

    public int getRun() {
        return run;
    }

    public int getAttempt() {
        return attempt;
    }

    public Long getJobExecutionId() {
        return jobExecutionId;
    }

    public int getWarnings() {
        return warnings;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getPendingKeysJson() {
        return pendingKeysJson;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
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

    public List<TableTask> getTables() {
        return tables;
    }
}
