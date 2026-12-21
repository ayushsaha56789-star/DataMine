package com.datamine.common.data;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * A database as an earlier version of DataMine left it, for the services' upgrade tests: the tables that version made
 * (a schema-only copy of a real database: {@code upgrade/h2-<version>.sql} or {@code upgrade/postgresql-<version>.sql}
 * in the service's test resources) with the rows of {@code upgrade/rows-<version>.sql}. {@link #start} runs the
 * service on it, so Flyway has to bring the tables up to date first.
 *
 * <p>H2 is a file database in a folder the test gives, where the service looks for it ({@code DATAMINE_DATA_DIR}).
 * PostgreSQL is a database of its own on the server {@value #PG_HOST} names (the CI backend job sets it), dropped
 * again by {@link #close}.
 */
public final class OldDatabase implements AutoCloseable {

    /** Names the PostgreSQL server for the PostgreSQL tests; they are skipped without it. */
    public static final String PG_HOST = "DATAMINE_IT_PG_HOST";

    private final String url;
    private final String user;
    private final String password;
    private final List<String> args;
    private final String adminUrl;
    private final String database;

    private OldDatabase(String url, String user, String password, List<String> args, String adminUrl, String database) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.args = args;
        this.adminUrl = adminUrl;
        this.database = database;
    }

    /**
     * @param name the database's name in the data folder: auth, connections, schema or migrations
     * @param version the DataMine version that made it: 1.0.1 or 1.1.0
     */
    public static OldDatabase h2(Path dataDir, String name, String version) throws SQLException {
        Path dir = dataDir.toAbsolutePath();
        OldDatabase db = new OldDatabase(
                "jdbc:h2:file:" + dir.resolve(name), "sa", "", List.of("--DATAMINE_DATA_DIR=" + dir), null, null);
        db.load("upgrade/h2-" + version + ".sql", "upgrade/rows-" + version + ".sql");
        return db;
    }

    /**
     * @param name a short name for the database, unique per service: auth, connections, schema or migrations
     * @param version the DataMine version that made it: 1.0.1 or 1.1.0
     */
    public static OldDatabase postgresql(String name, String version) throws SQLException {
        String server =
                "jdbc:postgresql://" + env(PG_HOST, "localhost") + ":" + env("DATAMINE_IT_PG_PORT", "5432") + "/";
        String adminUrl = server + env("DATAMINE_IT_PG_DB", "postgres");
        String user = env("DATAMINE_IT_PG_USER", "postgres");
        String password = env("DATAMINE_IT_PG_PASSWORD", "");
        String database = "upgrade_" + name + "_" + version.replace(".", "");
        try (Connection admin = DriverManager.getConnection(adminUrl, user, password);
                Statement s = admin.createStatement()) {
            s.execute("drop database if exists " + database + " with (force)");
            s.execute("create database " + database);
        }
        String url = server + database;
        OldDatabase db = new OldDatabase(
                url,
                user,
                password,
                List.of(
                        "--spring.profiles.active=postgres",
                        "--spring.datasource.url=" + url,
                        "--spring.datasource.username=" + user,
                        "--spring.datasource.password=" + password),
                adminUrl,
                database);
        db.load("upgrade/postgresql-" + version + ".sql", "upgrade/rows-" + version + ".sql");
        return db;
    }

    /** Starts the service on this database, with a web server on a free port and without Eureka. */
    public ConfigurableApplicationContext start(Class<?> application, String... more) {
        List<String> all = new ArrayList<>(args);
        all.add("--server.port=0");
        all.add("--eureka.client.enabled=false");
        all.addAll(List.of(more));
        return new SpringApplicationBuilder(application).run(all.toArray(String[]::new));
    }

    /** Runs statements on the database while the service is stopped. */
    public void execute(String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, user, password);
                Statement s = c.createStatement()) {
            for (String sql : statements) s.execute(sql);
        }
    }

    @Override
    public void close() throws SQLException {
        if (database == null) return; // H2: the test's folder goes with the test
        try (Connection admin = DriverManager.getConnection(adminUrl, user, password);
                Statement s = admin.createStatement()) {
            s.execute("drop database if exists " + database + " with (force)");
        }
    }

    private void load(String... resources) throws SQLException {
        List<String> statements = new ArrayList<>();
        for (String resource : resources) statements.addAll(statements(read(resource)));
        execute(statements.toArray(String[]::new));
    }

    /** The statements of a script: each ends with a semicolon at the end of a line; lines starting -- are left out. */
    static List<String> statements(String script) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : script.split("\\R")) {
            if (line.isBlank() || line.strip().startsWith("--")) continue;
            String trimmed = line.stripTrailing();
            if (trimmed.endsWith(";")) {
                current.append(trimmed, 0, trimmed.length() - 1);
                statements.add(current.toString());
                current.setLength(0);
            } else {
                current.append(line).append('\n');
            }
        }
        if (!current.toString().isBlank()) statements.add(current.toString());
        return statements;
    }

    private static String read(String resource) {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IllegalArgumentException("No " + resource + " on the test classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
