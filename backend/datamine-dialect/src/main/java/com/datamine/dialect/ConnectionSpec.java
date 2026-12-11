package com.datamine.dialect;

import java.util.Map;

/**
 * Everything needed to open a JDBC connection. Passwords live only in memory: never log or persist this record.
 *
 * @param oracleConnectMode {@code SERVICE_NAME} (default) or {@code SID}; ignored for other engines
 * @param jdbcUrlOverride   when not blank it replaces the generated URL
 * @param properties        extra driver properties (override DataMine defaults)
 */
public record ConnectionSpec(
        DatabaseType type,
        String host,
        Integer port,
        String database,
        String username,
        String password,
        boolean ssl,
        String oracleConnectMode,
        String jdbcUrlOverride,
        Map<String, String> properties) {

    public ConnectionSpec {
        if (type == null) throw new IllegalArgumentException("Database type is required");
        properties = properties == null ? Map.of() : Map.copyOf(properties);
    }

    public int effectivePort() {
        return port == null || port <= 0 ? type.defaultPort() : port;
    }

    @Override
    public String toString() {
        return "ConnectionSpec[" + type + " " + username + "@" + host + ":" + effectivePort() + "/" + database + "]";
    }
}
