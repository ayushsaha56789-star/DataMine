package com.datamine.connection.service;

import com.datamine.common.observability.DbCalls;
import com.datamine.common.web.ApiException;
import com.datamine.connection.config.ConnectionProperties;
import com.datamine.connection.dto.ExplorerDtos.PreviewData;
import com.datamine.connection.dto.ExplorerDtos.RowCount;
import com.datamine.connection.dto.ExplorerDtos.TableDetail;
import com.datamine.connection.dto.ExplorerDtos.TableSummary;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableRef;
import com.datamine.dialect.types.CanonicalType;

import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Browses a saved connection: schemas, tables, table structure, the first rows and row counts. Each call opens
 * one short-lived connection in read-only mode; only SQL built here (with quoted names read from the database's
 * own metadata) is executed.
 */
@Service
public class ExplorerService {

    static final int DEFAULT_PREVIEW_ROWS = 50;

    /** Used by drivers to abort calls that exceed the network timeout. */
    private final ExecutorService abortExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jdbc-abort");
        t.setDaemon(true);
        return t;
    });

    private final CredentialService credentials;
    private final ConnectionProperties properties;

    private final ObservationRegistry observations;

    public ExplorerService(
            CredentialService credentials, ConnectionProperties properties, ObservationRegistry observations) {
        this.credentials = credentials;
        this.properties = properties;
        this.observations = observations;
    }

    @PreDestroy
    void shutdown() {
        abortExecutor.shutdownNow();
    }

    public List<String> schemas(String id, boolean includeSystem) {
        return withConnection(id, (rc, reader, c) -> reader.schemas(includeSystem));
    }

    public List<TableSummary> tables(String id, String schema) {
        return withConnection(
                id,
                (rc, reader, c) -> reader.tables(resolveSchema(rc, reader, schema)).stream()
                        .map(TableSummary::from)
                        .toList());
    }

    public TableDetail detail(String id, String schema, String table) {
        return withConnection(id, (rc, reader, c) -> {
            String s = resolveSchema(rc, reader, schema);
            String t = require(table, "table", "Choose a table");
            return reader.table(s, t).map(TableDetail::from).orElseThrow(() -> tableNotFound(rc, s, t));
        });
    }

    public PreviewData preview(String id, String schema, String table, Integer limit) {
        int rows = limit == null ? DEFAULT_PREVIEW_ROWS : Math.max(1, Math.min(limit, properties.previewMaxRows()));
        return withConnection(id, (rc, reader, c) -> {
            String s = resolveSchema(rc, reader, schema);
            TableRef ref = findTable(rc, reader, s, table);
            List<ColumnMeta> columns = reader.columns(s, ref.name());
            List<String> names = columns.stream().map(ColumnMeta::name).toList();
            if (columns.isEmpty()) return new PreviewData(names, List.of(), false);

            Dialect dialect = reader.dialect();
            List<CanonicalType> types =
                    columns.stream().map(dialect::toCanonical).toList();
            // one row more than asked tells whether the table has more
            String sql = SqlBuilder.select(dialect, s, ref.name(), columns, types, null, List.of(), rows + 1);
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(properties.queryTimeoutSeconds());
                st.setMaxRows(rows + 1);
                st.setFetchSize(rows + 1);
                try (ResultSet rs = st.executeQuery(sql)) {
                    List<List<Object>> data = new ArrayList<>();
                    boolean truncated = false;
                    while (rs.next()) {
                        if (data.size() == rows) {
                            truncated = true;
                            break;
                        }
                        List<Object> row = new ArrayList<>(columns.size());
                        for (int i = 0; i < columns.size(); i++) row.add(PreviewValues.read(rs, i + 1, types.get(i)));
                        data.add(row);
                    }
                    return new PreviewData(names, data, truncated);
                }
            }
        });
    }

    public RowCount count(String id, String schema, String table) {
        return withConnection(id, (rc, reader, c) -> {
            String s = resolveSchema(rc, reader, schema);
            TableRef ref = findTable(rc, reader, s, table);
            String sql = SqlBuilder.count(reader.dialect(), s, ref.name(), null);
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(properties.queryTimeoutSeconds());
                try (ResultSet rs = st.executeQuery(sql)) {
                    return new RowCount(rs.next() ? rs.getLong(1) : 0);
                }
            }
        });
    }

    // ------------------------------------------------------------------ connection handling

    @FunctionalInterface
    private interface Work<T> {
        T run(ResolvedConnection connection, MetadataReader reader, Connection jdbc) throws SQLException;
    }

    private <T> T withConnection(String id, Work<T> work) {
        ResolvedConnection rc = credentials.resolve(id);
        try (Connection c = open(rc)) {
            return work.run(rc, new MetadataReader(c), c);
        } catch (SQLTimeoutException e) {
            throw timeout(rc);
        } catch (SQLException e) {
            if ("57014".equals(e.getSQLState())) throw timeout(rc); // PostgreSQL: statement cancelled by timeout
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY, "Could not read from " + rc.name() + ": " + ConnectionTester.describe(e));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Connection '" + rc.name() + "' cannot be used: " + e.getMessage());
        }
    }

    private Connection open(ResolvedConnection rc) throws SQLException {
        // each statement a span of the request's trace, without the statements' text: a preview's filter is the user's
        Connection c = DbCalls.open(
                observations,
                rc.spec().type().name(),
                rc.name(),
                false,
                () -> ConnectionTester.open(rc.spec(), properties.testTimeoutSeconds()));
        try {
            int networkTimeoutMs =
                    (int) properties.queryTimeout().plusSeconds(30).toMillis();
            c.setNetworkTimeout(abortExecutor, networkTimeoutMs);
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // the driver does not support it; statement timeouts still apply
        }
        try {
            c.setReadOnly(true);
        } catch (SQLException | RuntimeException ignored) {
            // a hint only; this service never writes
        }
        return c;
    }

    private ApiException timeout(ResolvedConnection rc) {
        return new ApiException(
                HttpStatus.GATEWAY_TIMEOUT,
                rc.name() + " did not answer within " + properties.queryTimeoutSeconds() + " seconds");
    }

    // ------------------------------------------------------------------ name resolution

    /** Finds the schema as the database spells it, so "hr" works for Oracle's HR. */
    private static String resolveSchema(ResolvedConnection rc, MetadataReader reader, String schema)
            throws SQLException {
        String wanted = require(schema, "schema", "Choose a schema");
        List<String> all = reader.schemas(true);
        for (String s : all) if (s.equals(wanted)) return s;
        for (String s : all) if (s.equalsIgnoreCase(wanted)) return s;
        throw new ApiException(HttpStatus.NOT_FOUND, "Schema " + wanted + " was not found in " + rc.name());
    }

    private static TableRef findTable(ResolvedConnection rc, MetadataReader reader, String schema, String table)
            throws SQLException {
        String wanted = require(table, "table", "Choose a table");
        List<TableRef> all = reader.tables(schema);
        for (TableRef t : all) if (t.name().equals(wanted)) return t;
        for (TableRef t : all) if (t.name().equalsIgnoreCase(wanted)) return t;
        throw tableNotFound(rc, schema, wanted);
    }

    private static ApiException tableNotFound(ResolvedConnection rc, String schema, String table) {
        return new ApiException(
                HttpStatus.NOT_FOUND, "Table " + schema + "." + table + " was not found in " + rc.name());
    }

    private static String require(String value, String field, String message) {
        if (value == null || value.isBlank()) throw ApiException.invalid(Map.of(field, message));
        return value.trim();
    }
}
