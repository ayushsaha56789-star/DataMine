package com.datamine.connection.domain;

import com.datamine.dialect.DatabaseType;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A saved database connection. The password and sensitive driver properties are stored encrypted only (see
 * {@link com.datamine.common.crypto.SecretCipher}); they never leave this service except through the internal
 * credentials endpoint.
 */
@Entity
@Table(
        name = "connection_profile",
        uniqueConstraints = @UniqueConstraint(name = "uk_connection_name", columnNames = "name_key"))
public class ConnectionProfile {

    @Id
    @Column(length = 36)
    private String id;

    @Version
    private long version;

    @Column(nullable = false, length = 100)
    private String name;

    /** Lower-case name, so the unique constraint ignores case. */
    @Column(name = "name_key", nullable = false, length = 100)
    private String nameKey;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "db_type", nullable = false, length = 20)
    private DatabaseType type;

    @Column(length = 255)
    private String host;

    private Integer port;

    @Column(name = "database_name", length = 128)
    private String database;

    @Column(length = 128)
    private String username;

    @Column(name = "password_secret", length = 2048)
    private String passwordSecret;

    @Column(length = 128)
    private String defaultSchema;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private Environment environment;

    private boolean ssl;

    @Column(length = 20)
    private String oracleConnectMode;

    @Column(length = 2000)
    private String jdbcUrlOverride;

    /** Extra driver properties; values of sensitive keys are stored encrypted. */
    @ElementCollection
    @CollectionTable(name = "connection_property", joinColumns = @JoinColumn(name = "connection_id"))
    @MapKeyColumn(name = "prop_key", length = 200)
    @Column(name = "prop_value", length = 4000)
    @BatchSize(size = 50)
    private Map<String, String> properties = new HashMap<>();

    @ElementCollection
    @CollectionTable(name = "connection_tag", joinColumns = @JoinColumn(name = "connection_id"))
    @Column(name = "tag", length = 40)
    @BatchSize(size = 50)
    private Set<String> tags = new HashSet<>();

    @Column(length = 1000)
    private String description;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 10)
    private TestStatus lastTestStatus;

    @Column(length = 1000)
    private String lastTestMessage;

    private Instant lastTestedAt;

    @Column(length = 255)
    private String serverVersion;

    @Column(nullable = false, length = 100)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(length = 100)
    private String updatedBy;

    @Column(nullable = false)
    private Instant updatedAt;

    protected ConnectionProfile() {}

    public ConnectionProfile(String createdBy, Instant now) {
        this.id = UUID.randomUUID().toString();
        this.createdBy = createdBy;
        this.createdAt = now;
        this.updatedBy = createdBy;
        this.updatedAt = now;
    }

    /** Copies the plain fields of a draft. Secrets are set separately, already encrypted. */
    public void apply(ConnectionDraft draft, String user, Instant now) {
        this.name = draft.name();
        this.nameKey = nameKey(draft.name());
        this.type = draft.type();
        this.host = draft.host();
        this.port = draft.port();
        this.database = draft.database();
        this.username = draft.username();
        this.defaultSchema = draft.defaultSchema();
        this.environment = draft.environment();
        this.ssl = draft.ssl();
        this.oracleConnectMode = draft.oracleConnectMode();
        this.jdbcUrlOverride = draft.jdbcUrlOverride();
        this.description = draft.description();
        this.tags.clear();
        this.tags.addAll(draft.tags());
        this.updatedBy = user;
        this.updatedAt = now;
    }

    public static String nameKey(String name) {
        return name == null ? null : name.trim().toLowerCase(Locale.ROOT);
    }

    /** After a change to how the connection opens, the last test no longer says anything about it. */
    public void clearTestResult() {
        this.lastTestStatus = null;
        this.lastTestMessage = null;
        this.lastTestedAt = null;
    }

    public void setPasswordSecret(String passwordSecret) {
        this.passwordSecret = passwordSecret;
    }

    public void replaceProperties(Map<String, String> stored) {
        this.properties.clear();
        this.properties.putAll(stored);
    }

    public String getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public DatabaseType getType() {
        return type;
    }

    public String getHost() {
        return host;
    }

    public Integer getPort() {
        return port;
    }

    public String getDatabase() {
        return database;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordSecret() {
        return passwordSecret;
    }

    public boolean hasPassword() {
        return passwordSecret != null;
    }

    public String getDefaultSchema() {
        return defaultSchema;
    }

    public Environment getEnvironment() {
        return environment;
    }

    public boolean isSsl() {
        return ssl;
    }

    public String getOracleConnectMode() {
        return oracleConnectMode;
    }

    public String getJdbcUrlOverride() {
        return jdbcUrlOverride;
    }

    public Map<String, String> getProperties() {
        return properties;
    }

    public Set<String> getTags() {
        return tags;
    }

    public String getDescription() {
        return description;
    }

    public TestStatus getLastTestStatus() {
        return lastTestStatus;
    }

    public String getLastTestMessage() {
        return lastTestMessage;
    }

    public Instant getLastTestedAt() {
        return lastTestedAt;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
