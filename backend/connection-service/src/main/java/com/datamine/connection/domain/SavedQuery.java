package com.datamine.connection.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Locale;

/**
 * A query someone saved in the SQL workspace, with the connection and schema it is meant for. A shared query is
 * listed for everyone who may run queries; only its owner changes or deletes it.
 */
@Entity
@Table(
        name = "saved_query",
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uk_saved_query_owner_name",
                        columnNames = {"owner", "name_key"}))
public class SavedQuery {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    @Column(nullable = false, length = 100)
    private String owner;

    @Column(nullable = false, length = 100)
    private String name;

    /** The name in lower case: one person cannot have two queries whose names differ only in case. */
    @Column(name = "name_key", nullable = false, length = 100)
    private String nameKey;

    @Column(length = 500)
    private String description;

    @Column(name = "sql_text", nullable = false, length = 100_000)
    private String sql;

    @Column(length = 36)
    private String connectionId;

    @Column(name = "schema_name", length = 128)
    private String schema;

    private boolean shared;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected SavedQuery() {}

    public SavedQuery(String owner, Instant now) {
        this.owner = owner;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static String key(String name) {
        return name == null ? null : name.trim().toLowerCase(Locale.ROOT);
    }

    public void apply(
            String name,
            String description,
            String sql,
            String connectionId,
            String schema,
            boolean shared,
            Instant now) {
        this.name = name.trim();
        this.nameKey = key(name);
        this.description = description == null || description.isBlank() ? null : description.trim();
        this.sql = sql;
        this.connectionId = connectionId == null || connectionId.isBlank() ? null : connectionId.trim();
        this.schema = schema == null || schema.isBlank() ? null : schema.trim();
        this.shared = shared;
        this.updatedAt = now;
    }

    public Long getId() {
        return id;
    }

    public String getOwner() {
        return owner;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getSql() {
        return sql;
    }

    public String getConnectionId() {
        return connectionId;
    }

    public String getSchema() {
        return schema;
    }

    public boolean isShared() {
        return shared;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
