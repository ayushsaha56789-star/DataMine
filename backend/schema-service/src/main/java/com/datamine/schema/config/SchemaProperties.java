package com.datamine.schema.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings of the schema service ({@code datamine.schema.*}).
 *
 * @param connectionServiceUrl fixed address of connection-service; empty = find it through Eureka
 * @param connectTimeout       how long opening a database connection may take
 * @param statementTimeout     limit for one DDL statement when applying a plan
 */
@ConfigurationProperties("datamine.schema")
public record SchemaProperties(
        String connectionServiceUrl,
        @DefaultValue("10s") Duration connectTimeout,
        @DefaultValue("5m") Duration statementTimeout) {

    public int connectTimeoutSeconds() {
        return (int) Math.max(1, connectTimeout.toSeconds());
    }

    public int statementTimeoutSeconds() {
        return (int) Math.max(1, statementTimeout.toSeconds());
    }
}
