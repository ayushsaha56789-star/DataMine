package com.datamine.migration.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;

/** Turns credentials from connection-service into the engine's connection settings. */
public final class Credentials {

    private Credentials() {}

    public static DatabaseType type(ConnectionCredentials c) {
        return DatabaseType.parse(c.type());
    }

    public static ConnectionSpec spec(ConnectionCredentials c) {
        return new ConnectionSpec(
                type(c),
                c.host(),
                c.port(),
                c.database(),
                c.username(),
                c.password(),
                c.ssl(),
                c.oracleConnectMode(),
                c.jdbcUrlOverride(),
                c.properties());
    }
}
