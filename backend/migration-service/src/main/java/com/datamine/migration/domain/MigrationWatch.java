package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/** A user who gets a message when a run of this migration ends, whoever started it. */
@Entity
@Table(
        name = "migration_watch",
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uk_watch",
                        columnNames = {"migrationId", "username"}))
public class MigrationWatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long migrationId;

    @Column(nullable = false, length = 100)
    private String username;

    @Column(nullable = false)
    private Instant since;

    protected MigrationWatch() {}

    public MigrationWatch(Long migrationId, String username, Instant since) {
        this.migrationId = migrationId;
        this.username = username;
        this.since = since;
    }

    public Long getId() {
        return id;
    }

    public Long getMigrationId() {
        return migrationId;
    }

    public String getUsername() {
        return username;
    }

    public Instant getSince() {
        return since;
    }
}
