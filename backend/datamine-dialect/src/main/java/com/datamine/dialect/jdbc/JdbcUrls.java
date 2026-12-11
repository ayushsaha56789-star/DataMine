package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;

/** Builds JDBC URLs. Credentials are never part of the URL. */
public final class JdbcUrls {

    private JdbcUrls() {}

    public static String build(ConnectionSpec spec) {
        if (spec.jdbcUrlOverride() != null && !spec.jdbcUrlOverride().isBlank()) {
            return spec.jdbcUrlOverride().trim();
        }
        require(spec.host(), "Host");
        require(spec.database(), "Database");
        String host = spec.host().trim();
        int port = spec.effectivePort();
        String db = spec.database().trim();
        return switch (spec.type()) {
            case ORACLE ->
                "SID".equalsIgnoreCase(spec.oracleConnectMode())
                        ? "jdbc:oracle:thin:@" + host + ":" + port + ":" + db
                        : "jdbc:oracle:thin:@" + (spec.ssl() ? "tcps://" : "//") + host + ":" + port + "/" + db;
            case SQLSERVER ->
                "jdbc:sqlserver://" + host + ":" + port + ";databaseName=" + db
                        + (spec.ssl() ? ";encrypt=true;trustServerCertificate=true" : ";encrypt=false");
            case POSTGRESQL ->
                "jdbc:postgresql://" + host + ":" + port + "/" + db + (spec.ssl() ? "?sslmode=require" : "");
            case DB2 -> "jdbc:db2://" + host + ":" + port + "/" + db + (spec.ssl() ? ":sslConnection=true;" : "");
        };
    }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
    }
}
