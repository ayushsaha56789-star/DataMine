package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;

import java.util.regex.Pattern;

/**
 * Builds JDBC URLs. Credentials are never part of the URL. Host and database go into the URL as they are, so only
 * plain names are accepted: anything else (a database name with {@code ?} or {@code ;}) could add driver options.
 */
public final class JdbcUrls {

    /** A DNS name or IPv4 address, or an IPv6 address in brackets. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._-]+|\\[[0-9A-Fa-f:.]+(%[A-Za-z0-9]+)?]");

    /** SQL Server also accepts a named instance: {@code host\INSTANCE}. */
    private static final Pattern SQLSERVER_HOST = Pattern.compile("[A-Za-z0-9._-]+(\\\\[A-Za-z0-9_$#-]+)?");

    /** Database, service name or SID: letters (any language), digits and {@code _ $ # . -}. */
    private static final Pattern DATABASE = Pattern.compile("[\\p{L}\\p{N}_$#.-]+");

    private JdbcUrls() {}

    /** Why a host cannot be used, or {@code null} when it is fine. */
    public static String hostProblem(DatabaseType type, String host) {
        if (host == null || host.isBlank()) return "Host is required";
        String h = host.trim();
        if (HOST.matcher(h).matches()
                || (type == DatabaseType.SQLSERVER && SQLSERVER_HOST.matcher(h).matches())) {
            return null;
        }
        return "Enter only a host name or IP address (no spaces, scheme, port or path)";
    }

    /** Why a database / service name cannot be used, or {@code null} when it is fine. */
    public static String databaseProblem(DatabaseType type, String database) {
        if (database == null || database.isBlank()) return type.databaseLabel() + " is required";
        if (DATABASE.matcher(database.trim()).matches()) return null;
        return "Use letters, digits and _ $ # . - only (or a custom JDBC URL)";
    }

    public static String build(ConnectionSpec spec) {
        if (spec.jdbcUrlOverride() != null && !spec.jdbcUrlOverride().isBlank()) {
            return spec.jdbcUrlOverride().trim();
        }
        check(hostProblem(spec.type(), spec.host()));
        check(databaseProblem(spec.type(), spec.database()));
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

    private static void check(String problem) {
        if (problem != null) throw new IllegalArgumentException(problem);
    }
}
