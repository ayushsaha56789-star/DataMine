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

/** A line of a migration's log, shown live in the UI. */
@Entity
@Table(name = "migration_log", indexes = @Index(name = "ix_migration_log_migration", columnList = "migrationId, id"))
public class MigrationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long migrationId;

    @Column(name = "logged_at", nullable = false)
    private Instant timestamp;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "log_level", nullable = false, length = 10)
    private LogLevel level;

    @Column(name = "table_name", length = 128)
    private String table;

    @Column(nullable = false, length = 4000)
    private String message;

    protected MigrationLog() {}

    public MigrationLog(Long migrationId, Instant timestamp, LogLevel level, String table, String message) {
        this.migrationId = migrationId;
        this.timestamp = timestamp;
        this.level = level;
        this.table = table;
        this.message = message.length() > 4000 ? message.substring(0, 3999) + "…" : message;
    }

    public Long getId() {
        return id;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public LogLevel getLevel() {
        return level;
    }

    public String getTable() {
        return table;
    }

    public String getMessage() {
        return message;
    }
}
