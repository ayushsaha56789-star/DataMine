package com.datamine.common.observability;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The calls DataMine makes to the user's databases, each as an observation named {@value #NAME}: a span in the
 * request's or the run's trace (so a failed migration can be followed from the click to the statement that failed,
 * with the database's error) and a timer for Prometheus ({@code datamine_db_seconds}), by engine and operation.
 *
 * <p>{@link #open} observes connecting; the connection it gives is wrapped so that each statement's execution is
 * observed too ({@code executeQuery}, {@code executeUpdate}, {@code executeBatch}, ...). Fetching the rows of a result
 * is not a call of its own. The statement's text goes in the span only when DataMine wrote it ({@code withText}): the
 * SQL workspace's queries are the user's and may hold values, so their spans say only what kind of statement ran.
 */
public final class DbCalls {

    /** The observation's name, and the metric's: {@code datamine_db_seconds}. */
    public static final String NAME = "datamine.db";

    private static final int MAX_TEXT = 1000;
    private static final Set<String> EXECUTE = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate", "executeBatch", "executeLargeBatch");

    private DbCalls() {}

    /** Opens a connection that is observed, observing the connecting as well. */
    public static Connection open(
            ObservationRegistry registry, String system, String connection, boolean withText, Opener opener)
            throws SQLException {
        String engine = system(system);
        Observation observation = observation(registry, engine, connection, "CONNECT", "connect " + engine);
        Connection opened;
        try {
            opened = observation.observeChecked(opener::open);
        } catch (SQLException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new SQLException(e);
        }
        return wrap(registry, opened, system, connection, withText);
    }

    /** The connection, its statements observed. */
    public static Connection wrap(
            ObservationRegistry registry, Connection connection, String system, String name, boolean withText) {
        if (registry == null || registry.isNoop() || Proxy.isProxyClass(connection.getClass())) return connection;
        Target target = new Target(registry, system(system), name);
        return (Connection) Proxy.newProxyInstance(
                DbCalls.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                new ConnectionCalls(connection, target, withText));
    }

    /** Opens the connection. */
    @FunctionalInterface
    public interface Opener {
        Connection open() throws SQLException;
    }

    private record Target(ObservationRegistry registry, String system, String connection) {}

    private static Observation observation(
            ObservationRegistry registry, String system, String connection, String operation, String name) {
        Observation observation = Observation.createNotStarted(NAME, registry)
                .contextualName(name)
                .lowCardinalityKeyValue(KeyValue.of("db.system", system == null ? "unknown" : system))
                .lowCardinalityKeyValue(KeyValue.of("db.operation", operation));
        if (connection != null) observation.highCardinalityKeyValue(KeyValue.of("datamine.connection", connection));
        return observation;
    }

    /** The engine as OpenTelemetry names it ({@code db.system}): postgresql, oracle, ... */
    private static String system(String system) {
        return system == null || system.isBlank() ? "unknown" : system.trim().toLowerCase(Locale.ROOT);
    }

    /** The statement's first word, upper case: SELECT, INSERT, CREATE, ... (OTHER for anything unusual). */
    static String operation(String sql) {
        if (sql == null) return "OTHER";
        String s = sql.stripLeading();
        // a leading comment or parenthesis
        while (s.startsWith("--") || s.startsWith("/*") || s.startsWith("(")) {
            if (s.startsWith("(")) {
                s = s.substring(1).stripLeading();
            } else if (s.startsWith("--")) {
                int end = s.indexOf('\n');
                s = end < 0 ? "" : s.substring(end + 1).stripLeading();
            } else {
                int end = s.indexOf("*/");
                s = end < 0 ? "" : s.substring(end + 2).stripLeading();
            }
        }
        int i = 0;
        while (i < s.length() && Character.isLetter(s.charAt(i))) i++;
        String word = s.substring(0, i).toUpperCase(Locale.ROOT);
        return switch (word) {
            case "SELECT", "WITH", "VALUES" -> "SELECT";
            case "INSERT", "UPDATE", "DELETE", "MERGE", "CREATE", "ALTER", "DROP", "TRUNCATE", "COMMENT", "CALL" ->
                word;
            default -> "OTHER";
        };
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static final class ConnectionCalls implements InvocationHandler {

        private final Connection connection;
        private final Target target;
        private final boolean withText;

        ConnectionCalls(Connection connection, Target target, boolean withText) {
            this.connection = connection;
            this.target = target;
            this.withText = withText;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("equals")) return args[0] == proxy;
            if (name.equals("hashCode")) return System.identityHashCode(proxy);
            Object result = call(connection, method, args);
            if (result instanceof Statement statement) {
                String sql = args != null && args.length > 0 && args[0] instanceof String text ? text : null;
                Class<?> type = result instanceof CallableStatement
                        ? CallableStatement.class
                        : result instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                return Proxy.newProxyInstance(
                        DbCalls.class.getClassLoader(),
                        new Class<?>[] {type},
                        new StatementCalls(statement, (Connection) proxy, target, withText, sql));
            }
            return result;
        }
    }

    private static final class StatementCalls implements InvocationHandler {

        private final Statement statement;
        private final Connection connection;
        private final Target target;
        private final boolean withText;
        /** A prepared statement's text; for a plain statement, the last batch's. */
        private volatile String sql;

        private final AtomicInteger batched = new AtomicInteger();

        StatementCalls(Statement statement, Connection connection, Target target, boolean withText, String sql) {
            this.statement = statement;
            this.connection = connection;
            this.target = target;
            this.withText = withText;
            this.sql = sql;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "equals" -> {
                    return args[0] == proxy;
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "getConnection" -> {
                    return connection;
                }
                case "addBatch" -> {
                    batched.incrementAndGet();
                    if (args != null && args.length == 1 && args[0] instanceof String text) sql = text;
                    return call(statement, method, args);
                }
                case "clearBatch" -> {
                    batched.set(0);
                    return call(statement, method, args);
                }
                default -> {
                    if (!EXECUTE.contains(name)) return call(statement, method, args);
                }
            }
            String text = args != null && args.length > 0 && args[0] instanceof String given ? given : sql;
            String operation = operation(text);
            boolean batch = name.startsWith("executeBatch") || name.startsWith("executeLargeBatch");
            Observation observation = observation(
                    target.registry(),
                    target.system(),
                    target.connection(),
                    operation,
                    operation + " " + target.system() + (batch ? " batch" : ""));
            if (batch) observation.highCardinalityKeyValue(KeyValue.of("db.operation.batch.size", batched.toString()));
            if (withText && text != null) {
                String shown = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + " ..." : text;
                observation.highCardinalityKeyValue(KeyValue.of("db.query.text", shown));
            }
            try {
                return observation.observeChecked(() -> {
                    try {
                        return call(statement, method, args);
                    } finally {
                        if (batch) batched.set(0);
                    }
                });
            } catch (Throwable e) {
                throw e;
            }
        }
    }
}
