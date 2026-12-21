package com.datamine.schema.domain;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.sync.ExistingTableStrategy;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One "apply" of a schema plan, kept as history. Connection names and types are copied, so the history still
 * reads well after a connection is renamed or deleted.
 */
@Entity
@Table(name = "sync_run", indexes = @Index(name = "ix_sync_run_started", columnList = "startedAt"))
public class SyncRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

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

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ApplyPhase phase;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ExistingTableStrategy strategy;

    private int tables;
    private int executed;
    private int failed;
    private int skipped;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private RunStatus status;

    @Column(nullable = false, length = 100)
    private String startedBy;

    @Column(nullable = false)
    private Instant startedAt;

    private long durationMs;

    @OneToMany(mappedBy = "run", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position")
    private List<SyncRunStatement> statements = new ArrayList<>();

    protected SyncRun() {}

    public SyncRun(
            String sourceConnectionId,
            String sourceConnectionName,
            DatabaseType sourceType,
            String sourceSchema,
            String targetConnectionId,
            String targetConnectionName,
            DatabaseType targetType,
            String targetSchema,
            ApplyPhase phase,
            ExistingTableStrategy strategy,
            int tables,
            String startedBy,
            Instant startedAt) {
        this.sourceConnectionId = sourceConnectionId;
        this.sourceConnectionName = sourceConnectionName;
        this.sourceType = sourceType;
        this.sourceSchema = sourceSchema;
        this.targetConnectionId = targetConnectionId;
        this.targetConnectionName = targetConnectionName;
        this.targetType = targetType;
        this.targetSchema = targetSchema;
        this.phase = phase;
        this.strategy = strategy;
        this.tables = tables;
        this.startedBy = startedBy;
        this.startedAt = startedAt;
    }

    public void addStatement(String table, String sql, boolean success, String error, long durationMs) {
        statements.add(new SyncRunStatement(this, statements.size(), table, sql, success, error, durationMs));
        executed++;
        if (!success) failed++;
    }

    /** Called once all statements ran (or were skipped after a failure). */
    public void finish(int skippedStatements, long durationMs) {
        this.skipped = skippedStatements;
        this.durationMs = durationMs;
        this.status = failed == 0 && skipped == 0
                ? RunStatus.SUCCESS
                : executed > failed ? RunStatus.PARTIAL : RunStatus.FAILED;
    }

    public Long getId() {
        return id;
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

    public String getTargetConnectionName() {
        return targetConnectionName;
    }

    public DatabaseType getTargetType() {
        return targetType;
    }

    public String getTargetSchema() {
        return targetSchema;
    }

    public ApplyPhase getPhase() {
        return phase;
    }

    public ExistingTableStrategy getStrategy() {
        return strategy;
    }

    public int getTables() {
        return tables;
    }

    public int getExecuted() {
        return executed;
    }

    public int getFailed() {
        return failed;
    }

    public int getSkipped() {
        return skipped;
    }

    public RunStatus getStatus() {
        return status;
    }

    public String getStartedBy() {
        return startedBy;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public List<SyncRunStatement> getStatements() {
        return statements;
    }
}
