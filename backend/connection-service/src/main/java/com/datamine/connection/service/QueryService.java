package com.datamine.connection.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.observability.DbCalls;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.connection.config.ConnectionProperties;
import com.datamine.connection.domain.QueryOutcome;
import com.datamine.connection.domain.QueryRun;
import com.datamine.connection.dto.QueryDtos.HistoryEntry;
import com.datamine.connection.dto.QueryDtos.QueryColumn;
import com.datamine.connection.dto.QueryDtos.QueryRequest;
import com.datamine.connection.dto.QueryDtos.QueryResult;
import com.datamine.connection.repository.QueryRunRepository;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.sql.ReadOnlySql;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * Runs the SQL people type in the SQL workspace, read-only. Each query is checked by {@link ReadOnlySql} (one
 * statement that reads), then runs on its own short-lived connection: in a read-only transaction where the
 * engine has one (PostgreSQL, Oracle), always rolled back, with a time limit and a row limit. Every query goes
 * into the audit trail and the person's history, including refused, failed and stopped ones.
 */
@Service
public class QueryService {

    private static final Logger log = LoggerFactory.getLogger(QueryService.class);

    static final String AUDIT_ACTION = "QUERY_RUN";
    private static final int AUDIT_SQL_CHARS = 500;
    /** Characters of values one result may hold before it stops early (about 10 MB of JSON). */
    static final long MAX_RESULT_CHARS = 10_000_000;

    private final CredentialService credentials;
    private final ConnectionProperties properties;
    private final QueryRunRepository runs;
    private final AuditLogger audit;
    private final Clock clock;
    private final MeterRegistry meters;
    private final ObservationRegistry observations;
    private final Semaphore slots;
    /** Queries running per person; guarded by itself. */
    private final Map<String, Integer> perUser = new HashMap<>();
    /** Running queries by the id their caller gave them. */
    private final Map<String, Running> running = new ConcurrentHashMap<>();

    /** Used by drivers to abort calls that exceed the network timeout. */
    private final ExecutorService abortExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jdbc-abort-sql");
        t.setDaemon(true);
        return t;
    });

    public QueryService(
            CredentialService credentials,
            ConnectionProperties properties,
            QueryRunRepository runs,
            AuditLogger audit,
            Clock clock,
            MeterRegistry meters,
            ObservationRegistry observations) {
        this.credentials = credentials;
        this.properties = properties;
        this.runs = runs;
        this.audit = audit;
        this.clock = clock;
        this.meters = meters;
        this.observations = observations;
        this.slots = new Semaphore(Math.max(1, properties.sql().maxRunning()));
    }

    @PreDestroy
    void shutdown() {
        abortExecutor.shutdownNow();
    }

    /** A query that runs now: who started it and the statement to cancel. */
    private static final class Running {
        final String username;
        volatile Statement statement;
        volatile boolean stopped;

        Running(String username) {
            this.username = username;
        }
    }

    /** Why a query did not return rows; {@code api} is what the caller gets. */
    private static final class Failure extends RuntimeException {
        final QueryOutcome outcome;
        final ApiException api;

        Failure(QueryOutcome outcome, ApiException api) {
            super(api.getMessage(), null, false, false);
            this.outcome = outcome;
            this.api = api;
        }
    }

    // ------------------------------------------------------------------ running

    public QueryResult run(String connectionId, QueryRequest request) {
        String user = CurrentUser.username();
        ConnectionProperties.Sql limits = properties.sql();
        String sql = request.sql();
        if (sql.length() > limits.maxLength()) {
            throw ApiException.invalid(Map.of("sql", "A query can have at most " + limits.maxLength() + " characters"));
        }
        String schema = request.schema() == null || request.schema().isBlank()
                ? null
                : request.schema().trim();
        ResolvedConnection rc = credentials.resolve(connectionId);
        DatabaseType engine = rc.spec().type();

        String statement;
        try {
            statement = ReadOnlySql.check(engine, sql);
        } catch (ReadOnlySql.Refused e) {
            remember(user, rc, schema, sql, QueryOutcome.REFUSED, e.getMessage(), null, false, null);
            audit.failure(AUDIT_ACTION, rc.name(), "Refused: " + e.getMessage() + " | " + forAudit(schema, sql));
            throw ApiException.badRequest(e.getMessage());
        }

        int limit = request.maxRows() == null
                ? limits.defaultRows()
                : Math.max(1, Math.min(request.maxRows(), limits.maxRows()));
        String runId = request.runId() == null ? UUID.randomUUID().toString() : request.runId();
        Running run = new Running(user);
        if (running.putIfAbsent(runId, run) != null) {
            throw ApiException.conflict("A query with this id is running already");
        }
        try {
            claimSlot(user, limits);
            long started = System.nanoTime();
            try {
                QueryResult result = execute(rc, engine, statement, schema, limit, run, started);
                remember(
                        user,
                        rc,
                        schema,
                        sql,
                        QueryOutcome.SUCCESS,
                        null,
                        result.rowCount(),
                        result.truncated(),
                        result.durationMs());
                audit.success(
                        AUDIT_ACTION,
                        rc.name(),
                        forAudit(schema, sql) + " | " + result.rowCount() + (result.truncated() ? "+" : "")
                                + " rows in " + result.durationMs() + " ms");
                return result;
            } catch (Failure f) {
                remember(user, rc, schema, sql, f.outcome, f.api.getMessage(), null, false, elapsed(started));
                audit.failure(
                        AUDIT_ACTION, rc.name(), f.outcome + ": " + f.api.getMessage() + " | " + forAudit(schema, sql));
                throw f.api;
            } finally {
                releaseSlot(user);
            }
        } finally {
            running.remove(runId);
        }
    }

    /** Stops a query of the caller's; it ends with "The query was stopped". */
    public void stop(String runId) {
        Running run = running.get(runId);
        if (run == null || !run.username.equals(CurrentUser.username())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "This query is not running: it may have finished");
        }
        run.stopped = true;
        Statement st = run.statement;
        if (st != null) {
            try {
                st.cancel();
            } catch (SQLException | RuntimeException e) {
                log.debug("Could not cancel a query: {}", e.getMessage());
            }
        }
    }

    private QueryResult execute(
            ResolvedConnection rc,
            DatabaseType engine,
            String statement,
            String schema,
            int limit,
            Running run,
            long started) {
        Connection c;
        try {
            c = open(rc);
        } catch (SQLException e) {
            throw new Failure(
                    QueryOutcome.FAILED,
                    new ApiException(
                            HttpStatus.BAD_GATEWAY,
                            "Could not connect to " + rc.name() + ": " + ConnectionTester.describe(e)));
        } catch (IllegalArgumentException e) {
            throw new Failure(
                    QueryOutcome.FAILED,
                    ApiException.badRequest("Connection '" + rc.name() + "' cannot be used: " + e.getMessage()));
        }
        try (c) {
            if (schema != null) useSchema(c, rc, engine, schema);
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                run.statement = st;
                if (run.stopped) throw stopped();
                st.setEscapeProcessing(false);
                st.setQueryTimeout(properties.sql().timeoutSeconds());
                readOnlyTransaction(engine, st);
                st.setMaxRows(limit + 1);
                st.setFetchSize(Math.min(limit + 1, 1000));
                boolean hasRows = st.execute(statement);
                // SQL Server may send row counts before the rows
                for (int skipped = 0; !hasRows && st.getUpdateCount() != -1 && skipped < 100; skipped++) {
                    hasRows = st.getMoreResults();
                }
                if (run.stopped) throw stopped();
                if (!hasRows) return new QueryResult(List.of(), List.of(), 0, false, limit, false, elapsed(started));
                try (ResultSet rs = st.getResultSet()) {
                    return read(engine, rs, limit, run, started);
                }
            } finally {
                try {
                    c.rollback();
                } catch (SQLException | RuntimeException ignored) {
                    // closing the connection ends the transaction too
                }
            }
        } catch (Failure f) {
            throw f;
        } catch (SQLTimeoutException e) {
            throw run.stopped ? stopped() : timeout(rc);
        } catch (SQLException e) {
            if (run.stopped) throw stopped();
            if ("57014".equals(e.getSQLState())) throw timeout(rc); // PostgreSQL and Db2: cancelled by the timeout
            throw new Failure(QueryOutcome.FAILED, ApiException.badRequest(ConnectionTester.describe(e)));
        }
    }

    /**
     * PostgreSQL and Oracle enforce a read-only transaction: no statement in it can change data. Oracle's driver
     * only records {@code setReadOnly}, so the transaction is started here. PostgreSQL reads backslashes in
     * strings as {@link ReadOnlySql} does.
     */
    private static void readOnlyTransaction(DatabaseType engine, Statement st) throws SQLException {
        switch (engine) {
            case POSTGRESQL -> {
                st.execute("SET TRANSACTION READ ONLY");
                st.execute("SET LOCAL standard_conforming_strings TO on");
            }
            case ORACLE -> st.execute("SET TRANSACTION READ ONLY");
            default -> {
                // SQL Server and Db2 have no read-only transaction: the statement check and the rollback guard
            }
        }
    }

    /** Unqualified names refer to the chosen schema; SQL Server keeps the user's default schema. */
    private void useSchema(Connection c, ResolvedConnection rc, DatabaseType engine, String wanted)
            throws SQLException {
        if (engine == DatabaseType.SQLSERVER) return;
        MetadataReader reader = new MetadataReader(c);
        String schema = null;
        List<String> all = reader.schemas(true);
        for (String s : all) if (s.equals(wanted)) schema = s;
        if (schema == null) for (String s : all) if (s.equalsIgnoreCase(wanted)) schema = s;
        if (schema == null) {
            throw new Failure(
                    QueryOutcome.FAILED,
                    new ApiException(HttpStatus.NOT_FOUND, "Schema " + wanted + " was not found in " + rc.name()));
        }
        Dialect dialect = reader.dialect();
        String quoted = dialect.quote(schema);
        String sql = switch (engine) {
            case POSTGRESQL -> "SET search_path TO " + quoted + (schema.equals("public") ? "" : ", public");
            case ORACLE -> "ALTER SESSION SET CURRENT_SCHEMA = " + quoted;
            default -> "SET SCHEMA " + quoted;
        };
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(properties.testTimeoutSeconds());
            st.execute(sql);
        }
    }

    private QueryResult read(DatabaseType engine, ResultSet rs, int limit, Running run, long started)
            throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        Dialect dialect = Dialects.of(engine);
        List<QueryColumn> columns = new ArrayList<>(n);
        List<CanonicalType> types = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            String name = md.getColumnLabel(i);
            if (name == null || name.isBlank()) name = md.getColumnName(i);
            if (name == null || name.isBlank()) name = "column " + i;
            Integer precision = number(md, i, true);
            Integer scale = number(md, i, false);
            ColumnMeta meta = new ColumnMeta(
                    name, i, md.getColumnType(i), md.getColumnTypeName(i), precision, scale, true, null, false, null);
            CanonicalType type;
            try {
                type = dialect.toCanonical(meta);
            } catch (RuntimeException e) {
                type = CanonicalType.of(CanonicalKind.CLOB).asText("read as text");
            }
            types.add(type);
            boolean numeric = type.kind().isNumeric() && !type.readAsText();
            columns.add(new QueryColumn(name, meta.displayType(), type.kind().name(), numeric));
        }

        List<List<Object>> rows = new ArrayList<>();
        boolean truncated = false;
        boolean sizeLimited = false;
        long chars = 0;
        while (rs.next()) {
            if (run.stopped) throw stopped();
            if (rows.size() == limit) {
                truncated = true;
                break;
            }
            List<Object> row = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Object value = cell(rs, i + 1, types.get(i));
                chars += value instanceof String s ? s.length() + 2 : 8;
                row.add(value);
            }
            rows.add(row);
            if (chars > MAX_RESULT_CHARS) {
                sizeLimited = true;
                truncated = rs.next();
                break;
            }
        }
        return new QueryResult(columns, rows, rows.size(), truncated, limit, sizeLimited, elapsed(started));
    }

    /** A value as the preview shows it; what cannot be converted is shown as the driver's text. */
    private static Object cell(ResultSet rs, int index, CanonicalType type) {
        try {
            return PreviewValues.read(rs, index, type);
        } catch (SQLException | RuntimeException e) {
            try {
                return PreviewValues.toJson(rs.getString(index));
            } catch (SQLException | RuntimeException again) {
                return "<cannot read: " + again.getMessage() + ">";
            }
        }
    }

    private static Integer number(ResultSetMetaData md, int column, boolean precision) {
        try {
            int v = precision ? md.getPrecision(column) : md.getScale(column);
            return precision ? (v > 0 ? v : null) : (v >= 0 ? v : null);
        } catch (SQLException | RuntimeException e) {
            return null;
        }
    }

    private Connection open(ResolvedConnection rc) throws SQLException {
        // each statement a span of the request's trace, the user's own SQL, which may hold values: the spans say only
        // what kind of statement ran
        Connection c = DbCalls.open(
                observations,
                rc.spec().type().name(),
                rc.name(),
                false,
                () -> ConnectionTester.open(rc.spec(), properties.testTimeoutSeconds()));
        try {
            int networkTimeoutMs =
                    (int) properties.sql().timeout().plusSeconds(30).toMillis();
            c.setNetworkTimeout(abortExecutor, networkTimeoutMs);
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // the driver does not support it; the statement timeout still applies
        }
        try {
            c.setReadOnly(true);
        } catch (SQLException | RuntimeException ignored) {
            // a hint; the read-only transaction and the rollback are what count
        }
        return c;
    }

    private static Failure stopped() {
        return new Failure(QueryOutcome.STOPPED, ApiException.conflict("The query was stopped"));
    }

    private Failure timeout(ResolvedConnection rc) {
        return new Failure(
                QueryOutcome.TIMEOUT,
                new ApiException(
                        HttpStatus.GATEWAY_TIMEOUT,
                        "The query ran longer than " + properties.sql().timeoutSeconds() + " seconds on " + rc.name()
                                + " and was stopped"));
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private void claimSlot(String user, ConnectionProperties.Sql limits) {
        synchronized (perUser) {
            int mine = perUser.getOrDefault(user, 0);
            if (mine >= limits.maxRunningPerUser()) {
                throw new ApiException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "You have " + mine + " queries running already: wait for one to finish or stop it");
            }
            if (!slots.tryAcquire()) {
                throw new ApiException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "The server is running " + limits.maxRunning() + " queries already: try again in a moment");
            }
            perUser.put(user, mine + 1);
        }
    }

    private void releaseSlot(String user) {
        synchronized (perUser) {
            slots.release();
            perUser.computeIfPresent(user, (k, v) -> v <= 1 ? null : v - 1);
        }
    }

    // ------------------------------------------------------------------ history

    public List<HistoryEntry> history(int limit) {
        int n = Math.max(1, Math.min(limit, properties.sql().historyKept()));
        return runs.findByUsernameOrderByIdDesc(CurrentUser.username(), PageRequest.of(0, n)).stream()
                .map(HistoryEntry::from)
                .toList();
    }

    public void clearHistory() {
        runs.deleteByUser(CurrentUser.username());
    }

    private void remember(
            String user,
            ResolvedConnection rc,
            String schema,
            String sql,
            QueryOutcome outcome,
            String message,
            Integer rowCount,
            boolean truncated,
            Long durationMs) {
        Counter.builder("datamine.queries")
                .description("Queries run in the SQL workspace, by outcome and engine")
                .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .tag("db.system", rc.spec().type().name().toLowerCase(Locale.ROOT))
                .register(meters)
                .increment();
        try {
            runs.save(new QueryRun(
                    user,
                    rc.id(),
                    rc.name(),
                    schema,
                    sql,
                    outcome,
                    message,
                    rowCount,
                    truncated,
                    durationMs,
                    clock.instant()));
            int kept = Math.max(1, properties.sql().historyKept());
            List<Long> older = runs.newestIds(user, PageRequest.of(1, kept));
            if (!older.isEmpty()) runs.deleteUpTo(user, older.getFirst());
        } catch (RuntimeException e) {
            log.warn("Could not keep a query in the history of {}: {}", user, e.getMessage());
        }
    }

    /** The schema and the query on one line, cut for the audit trail. */
    static String forAudit(String schema, String sql) {
        String flat = sql.strip().replaceAll("\\s+", " ");
        if (flat.length() > AUDIT_SQL_CHARS) flat = flat.substring(0, AUDIT_SQL_CHARS - 1) + "…";
        return (schema == null ? "" : "schema " + schema + ": ") + flat;
    }
}
