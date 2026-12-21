package com.datamine.schema.domain;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.types.TypeMappingRule;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * A custom type mapping: columns whose native type is {@code sourceTypeName} (on {@code sourceDb}, or any engine
 * when null) get {@code targetDefinition} on {@code targetDb} (or any engine when null).
 */
@Entity
@Table(name = "mapping_rule", uniqueConstraints = @UniqueConstraint(name = "uk_mapping_rule", columnNames = "rule_key"))
public class MappingRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private DatabaseType sourceDb;

    @Column(nullable = false, length = 60)
    private String sourceTypeName;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private DatabaseType targetDb;

    @Column(nullable = false, length = 200)
    private String targetDefinition;

    @Column(length = 500)
    private String description;

    /** source|TYPE|target with ANY for null, so the unique constraint also covers "any engine". */
    @Column(name = "rule_key", nullable = false, length = 100)
    private String ruleKey;

    @Column(nullable = false, length = 100)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    protected MappingRule() {}

    public MappingRule(
            DatabaseType sourceDb,
            String sourceTypeName,
            DatabaseType targetDb,
            String targetDefinition,
            String description,
            String createdBy,
            Instant createdAt) {
        this.sourceDb = sourceDb;
        this.sourceTypeName = sourceTypeName;
        this.targetDb = targetDb;
        this.targetDefinition = targetDefinition;
        this.description = description;
        this.ruleKey = key(sourceDb, sourceTypeName, targetDb);
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public static String key(DatabaseType sourceDb, String sourceTypeName, DatabaseType targetDb) {
        return (sourceDb == null ? "ANY" : sourceDb.name()) + "|" + sourceTypeName + "|"
                + (targetDb == null ? "ANY" : targetDb.name());
    }

    public TypeMappingRule toRule() {
        return new TypeMappingRule(sourceDb, sourceTypeName, targetDb, targetDefinition);
    }

    /** Rules naming both engines win over rules naming one, which win over "any to any". */
    public int specificity() {
        return (sourceDb == null ? 0 : 1) + (targetDb == null ? 0 : 1);
    }

    public Long getId() {
        return id;
    }

    public DatabaseType getSourceDb() {
        return sourceDb;
    }

    public String getSourceTypeName() {
        return sourceTypeName;
    }

    public DatabaseType getTargetDb() {
        return targetDb;
    }

    public String getTargetDefinition() {
        return targetDefinition;
    }

    public String getDescription() {
        return description;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
