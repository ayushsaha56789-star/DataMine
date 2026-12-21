package com.datamine.connection.domain;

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

/** One query someone ran (or tried to run) in the SQL workspace: their history. */
@Entity
@Table(name = "query_run", indexes = @Index(name = "ix_query_run_user", columnList = "username, id"))
public class QueryRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String username;

    @Column(nullable = false, length = 36)
    private String connectionId;

    @Column(length = 100)
    private String connectionName;

    @Column(name = "schema_name", length = 128)
    private String schema;

    @Column(name = "sql_text", nullable = false, length = 100_000)
    private String sql;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private QueryOutcome outcome;

    @Column(length = 1000)
    private String message;

    private Integer rowCount;

    private boolean truncated;

    private Long durationMs;

    @Column(nullable = false)
    private Instant ranAt;

    protected QueryRun() {}

    public QueryRun(
            String username,
            String connectionId,
            String connectionName,
            String schema,
            String sql,
            QueryOutcome outcome,
            String message,
            Integer rowCount,
            boolean truncated,
            Long durationMs,
            Instant ranAt) {
        this.username = username;
        this.connectionId = connectionId;
        this.connectionName = cut(connectionName, 100);
        this.schema = cut(schema, 128);
        this.sql = cut(sql, 100_000);
        this.outcome = outcome;
        this.message = cut(message, 1000);
        this.rowCount = rowCount;
        this.truncated = truncated;
        this.durationMs = durationMs;
        this.ranAt = ranAt;
    }

    private static String cut(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getConnectionId() {
        return connectionId;
    }

    public String getConnectionName() {
        return connectionName;
    }

    public String getSchema() {
        return schema;
    }

    public String getSql() {
        return sql;
    }

    public QueryOutcome getOutcome() {
        return outcome;
    }

    public String getMessage() {
        return message;
    }

    public Integer getRowCount() {
        return rowCount;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public Instant getRanAt() {
        return ranAt;
    }
}
