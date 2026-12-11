package com.datamine.schema.client;

import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;

import java.util.Map;

/**
 * A connection's credentials as connection-service hands them out ({@code GET /internal/connections/{id}}). Kept
 * in memory for one request only; {@link #toString()} hides the password.
 */
public record RemoteConnection(
        String id,
        String name,
        DatabaseType type,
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

    public ConnectionSpec spec() {
        return new ConnectionSpec(
                type, host, port, database, username, password, ssl, oracleConnectMode, jdbcUrlOverride, properties);
    }

    @Override
    public String toString() {
        return "RemoteConnection[" + id + " " + name + " " + type + "]";
    }
}
