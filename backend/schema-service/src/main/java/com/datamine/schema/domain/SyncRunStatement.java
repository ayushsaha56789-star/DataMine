package com.datamine.schema.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.Length;

/** One statement of an applied plan and how it went. */
@Entity
@Table(name = "sync_run_statement")
public class SyncRunStatement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id")
    private SyncRun run;

    @Column(nullable = false)
    private int position;

    @Column(name = "table_name", length = 255)
    private String table;

    @Column(name = "sql_text", nullable = false, length = Length.LONG32)
    private String sql;

    @Column(nullable = false)
    private boolean success;

    @Column(length = 4000)
    private String error;

    private long durationMs;

    protected SyncRunStatement() {}

    SyncRunStatement(
            SyncRun run, int position, String table, String sql, boolean success, String error, long durationMs) {
        this.run = run;
        this.position = position;
        this.table = table;
        this.sql = sql;
        this.success = success;
        this.error = error;
        this.durationMs = durationMs;
    }

    public String getTable() {
        return table;
    }

    public String getSql() {
        return sql;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getError() {
        return error;
    }

    public long getDurationMs() {
        return durationMs;
    }
}
