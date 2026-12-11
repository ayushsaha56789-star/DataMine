package com.datamine.migration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings of the migration service ({@code datamine.migration.*}).
 *
 * @param schemaServiceUrl   fixed address of schema-service (custom type rules); empty = find it through Eureka
 * @param connectTimeout     how long opening a database connection may take
 * @param queryTimeout       limit for row counts and finishing statements (indexes, keys); copying has none
 * @param maxConcurrentJobs  migrations running at the same time; more wait as QUEUED
 * @param previewMaxRows     the largest transform preview a caller may ask for
 * @param loggedSkipsPerTable skipped rows written to the log one by one per table (the rest are counted)
 */
@ConfigurationProperties("datamine.migration")
public record MigrationProperties(
        String schemaServiceUrl,
        @DefaultValue("15s") Duration connectTimeout,
        @DefaultValue("30m") Duration queryTimeout,
        @DefaultValue("4") int maxConcurrentJobs,
        @DefaultValue("100") int previewMaxRows,
        @DefaultValue("20") int loggedSkipsPerTable) {

    public int connectTimeoutSeconds() {
        return (int) Math.max(1, connectTimeout.toSeconds());
    }

    public int queryTimeoutSeconds() {
        return (int) Math.max(1, queryTimeout.toSeconds());
    }
}
