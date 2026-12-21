package com.datamine.schema.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.observability.DbCalls;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.schema.config.SchemaProperties;

import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Opens short-lived connections to the user's databases, with timeouts, and turns failures into clear errors. */
@Component
public class JdbcSessions {

    private final ExecutorService abortExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jdbc-abort");
        t.setDaemon(true);
        return t;
    });

    private final SchemaProperties properties;
    private final ObservationRegistry observations;

    public JdbcSessions(SchemaProperties properties, ObservationRegistry observations) {
        this.properties = properties;
        this.observations = observations;
    }

    @PreDestroy
    void shutdown() {
        abortExecutor.shutdownNow();
    }

    /**
     * @param readOnly true for reading metadata (a hint to the driver), false for applying DDL
     */
    public Connection open(ConnectionCredentials rc, boolean readOnly) {
        Connection c;
        try {
            ConnectionSpec spec = Credentials.spec(rc);
            // each statement a span of the request's trace, with its text (the DDL DataMine wrote)
            c = DbCalls.open(
                    observations,
                    spec.type().name(),
                    rc.name(),
                    true,
                    () -> ConnectionTester.open(spec, properties.connectTimeoutSeconds()));
        } catch (SQLException e) {
            throw unreachable(rc, e);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Connection '" + rc.name() + "' cannot be used: " + e.getMessage());
        }
        try {
            int ms = (int) properties.statementTimeout().plusSeconds(30).toMillis();
            c.setNetworkTimeout(abortExecutor, ms);
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // not supported by the driver: statement timeouts still apply
        }
        try {
            c.setReadOnly(readOnly);
        } catch (SQLException | RuntimeException ignored) {
            // a hint only
        }
        return c;
    }

    public static ApiException unreachable(ConnectionCredentials rc, SQLException e) {
        return new ApiException(
                HttpStatus.BAD_GATEWAY, "Could not work with " + rc.name() + ": " + ConnectionTester.describe(e));
    }
}
