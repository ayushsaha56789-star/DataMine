package com.datamine.migration.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.observability.DbCalls;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.migration.config.MigrationProperties;

import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Opens connections to the user's databases for requests (errors become problem details) and for jobs. */
@Component
public class JdbcSessions {

    private final ExecutorService abortExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jdbc-abort");
        t.setDaemon(true);
        return t;
    });

    private final MigrationProperties properties;
    private final ObservationRegistry observations;

    public JdbcSessions(MigrationProperties properties, ObservationRegistry observations) {
        this.properties = properties;
        this.observations = observations;
    }

    @PreDestroy
    void shutdown() {
        abortExecutor.shutdownNow();
    }

    /**
     * For batch jobs. {@code networkTimeoutMs} 0 means none (a long copy must not be cut off).
     *
     * @param readOnly   a hint for the source side (PostgreSQL enforces it inside transactions)
     * @param autoCommit false for readers that stream (PostgreSQL needs it for the fetch size) and for writers
     */
    public Connection open(ConnectionCredentials c, boolean readOnly, boolean autoCommit, int networkTimeoutMs)
            throws SQLException {
        ConnectionSpec spec = Credentials.spec(c);
        // each statement a span of the run's trace, with its text (DataMine writes them)
        Connection connection = DbCalls.open(
                observations,
                spec.type().name(),
                c.name(),
                true,
                () -> ConnectionTester.open(spec, properties.connectTimeoutSeconds()));
        try {
            if (networkTimeoutMs > 0) connection.setNetworkTimeout(abortExecutor, networkTimeoutMs);
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // not supported by the driver
        }
        try {
            connection.setReadOnly(readOnly);
        } catch (SQLException | RuntimeException ignored) {
            // a hint only
        }
        try {
            connection.setAutoCommit(autoCommit);
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    /** For requests: short metadata work; failures become problem details. */
    public Connection openForRequest(ConnectionCredentials c) {
        try {
            int ms = (int) properties.connectTimeout().multipliedBy(4).toMillis();
            return open(c, true, true, ms);
        } catch (SQLException e) {
            throw unreachable(c, e);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Connection '" + c.name() + "' cannot be used: " + e.getMessage());
        }
    }

    public static ApiException unreachable(ConnectionCredentials c, SQLException e) {
        return new ApiException(
                HttpStatus.BAD_GATEWAY, "Could not work with " + c.name() + ": " + ConnectionTester.describe(e));
    }
}
