package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.Dialects;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/** Opens a single connection (no pool), runs the engine's test query and reports what it found. */
public final class ConnectionTester {

    public record Outcome(
            boolean success,
            String message,
            long latencyMs,
            String databaseProduct,
            String databaseVersion,
            String driverVersion,
            String jdbcUrl) {}

    private ConnectionTester() {}

    public static Outcome test(ConnectionSpec spec, int timeoutSeconds) {
        long start = System.nanoTime();
        String url;
        try {
            DriverPropertyPolicy.enforce(spec);
            url = JdbcUrls.build(spec);
        } catch (IllegalArgumentException e) {
            return new Outcome(false, e.getMessage(), 0, null, null, null, null);
        }
        try (Connection connection = open(spec, timeoutSeconds)) {
            try (Statement st = connection.createStatement()) {
                st.setQueryTimeout(timeoutSeconds);
                st.execute(Dialects.of(spec.type()).testQuery());
            }
            DatabaseMetaData md = connection.getMetaData();
            long ms = (System.nanoTime() - start) / 1_000_000;
            return new Outcome(
                    true,
                    "Connected in " + ms + " ms",
                    ms,
                    md.getDatabaseProductName(),
                    md.getDatabaseProductVersion(),
                    md.getDriverVersion(),
                    url);
        } catch (SQLException | RuntimeException e) {
            long ms = (System.nanoTime() - start) / 1_000_000;
            return new Outcome(false, describe(e), ms, null, null, null, url);
        }
    }

    /**
     * Opens an unpooled connection with timeouts applied.
     *
     * @throws IllegalArgumentException when the spec is incomplete or breaks {@link DriverPropertyPolicy}
     */
    public static Connection open(ConnectionSpec spec, int timeoutSeconds) throws SQLException {
        DriverPropertyPolicy.enforce(spec);
        String url = JdbcUrls.build(spec);
        Driver driver = loadDriver(spec);
        Properties props = DriverProperties.forSpec(spec, timeoutSeconds);
        if (spec.username() != null) props.setProperty("user", spec.username());
        if (spec.password() != null) props.setProperty("password", spec.password());
        Connection connection = driver.connect(url, props);
        if (connection == null)
            throw new SQLException("The " + spec.type().label() + " driver does not accept URL " + url);
        return connection;
    }

    private static Driver loadDriver(ConnectionSpec spec) throws SQLException {
        try {
            return (Driver) Class.forName(spec.type().driverClass())
                    .getDeclaredConstructor()
                    .newInstance();
        } catch (ReflectiveOperationException e) {
            throw new SQLException("JDBC driver " + spec.type().driverClass() + " is not available", e);
        }
    }

    /** Short, readable error text from a (possibly nested) exception. */
    public static String describe(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (root != e && root.getMessage() != null && !msg.contains(root.getMessage())) {
            msg = msg + " (" + root.getMessage() + ")";
        }
        return msg.length() > 1000 ? msg.substring(0, 1000) + "..." : msg;
    }
}
