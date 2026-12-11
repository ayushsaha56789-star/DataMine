package com.datamine.common.client;

import java.util.Map;

/**
 * A connection's credentials as connection-service hands them out ({@code GET /internal/connections/{id}}). Kept
 * in memory only, never stored by the receiving service; {@link #toString()} hides the password.
 *
 * @param type ORACLE, SQLSERVER, POSTGRESQL or DB2
 */
public record ConnectionCredentials(
        String id,
        String name,
        String type,
        String host,
        int port,
        String database,
        String username,
        String password,
        String defaultSchema,
        boolean ssl,
        String oracleConnectMode,
        String jdbcUrlOverride,
        Map<String, String> properties,
        String jdbcUrl) {

    @Override
    public String toString() {
        return "ConnectionCredentials[" + id + " " + name + " " + type + "]";
    }
}
