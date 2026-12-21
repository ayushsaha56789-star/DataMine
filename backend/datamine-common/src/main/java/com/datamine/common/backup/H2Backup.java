package com.datamine.common.backup;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.ApiException;

import org.springframework.http.HttpStatus;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * A copy of the service's own H2 database while it runs, as a database file, {@code <name>.mv.db}, so that restoring
 * it is copying it back with DataMine stopped. Into {@code <datamine.backup.dir>/<backup name>/}, readable by its
 * owner only: the file holds password hashes and the saved passwords (encrypted with the key file, which
 * {@code scripts/backup.sh} copies beside it).
 *
 * <p>The copy is every table as one moment saw it: H2 writes them out as SQL ({@code SCRIPT}) in one serializable
 * transaction, so writes go on meanwhile, and the SQL is loaded into a new database file that is then closed. Not
 * {@code BACKUP TO} or a copy of the file: in a database file with some history, H2 puts new changes where a copy of
 * the open file does not find them, so such a copy can lack minutes of work.
 *
 * <p>A service on PostgreSQL (Docker) answers 409: {@code pg_dump} makes those backups (the backup service in
 * {@code compose.yml}).
 */
public class H2Backup {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}");

    private final DataSource dataSource;
    private final Path dir;
    private final String service;
    private final Supplier<AuditLogger> audit;
    private final String username;
    private final String password;

    /**
     * @param username the user the service signs in to its database with, and its password: the copy is made with
     *                 them, so the service signs in to a restored copy as before
     */
    public H2Backup(
            DataSource dataSource,
            Path dir,
            String service,
            Supplier<AuditLogger> audit,
            String username,
            String password) {
        this.dataSource = dataSource;
        this.dir = dir.toAbsolutePath().normalize();
        this.service = service;
        this.audit = audit;
        this.username = username;
        this.password = password == null ? "" : password;
    }

    public Path dir() {
        return dir;
    }

    /**
     * @param folder the backup's folder: the file, its size, and the folder it is in
     */
    public record Result(String service, String database, String folder, String file, long bytes) {}

    public Result backup(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.contains("..")) {
            throw ApiException.badRequest("A backup's name is letters, digits, '.', '_' and '-' (up to 100)");
        }
        try (Connection c = dataSource.getConnection()) {
            String product = c.getMetaData().getDatabaseProductName();
            if (!"H2".equalsIgnoreCase(product)) {
                throw ApiException.conflict("The database of " + service + " is " + product
                        + ": back it up with its own tools (for PostgreSQL in Docker, the backup service of"
                        + " compose.yml; docs/SETUP.md, Backups).");
            }
            Path folder = dir.resolve(name);
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
                ownerOnly(dir, "rwx------");
            }
            if (!Files.isDirectory(folder)) {
                Files.createDirectories(folder);
                ownerOnly(folder, "rwx------");
            }
            String database = fileName(c.getMetaData().getURL());
            String work = "." + database + "-" + UUID.randomUUID();
            Path script = folder.resolve(work + ".sql");
            Path building = folder.resolve(work);
            Path built = folder.resolve(work + ".mv.db");
            try {
                export(c, script);
                load(script, building);
                ownerOnly(built, "rw-------");
                Path file = folder.resolve(database + ".mv.db");
                Files.move(built, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                Result result = new Result(
                        service, "H2", folder.toString(), file.getFileName().toString(), Files.size(file));
                record(
                        name,
                        "copied " + result.file() + " (" + result.bytes() + " bytes) into " + folder,
                        AuditOutcome.SUCCESS);
                return result;
            } finally {
                Files.deleteIfExists(script);
                Files.deleteIfExists(built);
                Files.deleteIfExists(folder.resolve(work + ".trace.db"));
            }
        } catch (SQLException e) {
            record(name, e.getMessage(), AuditOutcome.FAILURE);
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "The backup of " + service + " failed: " + e.getMessage());
        } catch (IOException e) {
            record(name, e.getMessage(), AuditOutcome.FAILURE);
            throw new UncheckedIOException("The backup of " + service + " could not be written: " + e.getMessage(), e);
        }
    }

    /** The database's name: the file name in its address ({@code jdbc:h2:file:/data/auth;...} gives auth). */
    static String fileName(String url) {
        String path = url.replaceFirst("(?i)^jdbc:h2:", "").split(";", 2)[0];
        if (path.regionMatches(true, 0, "mem:", 0, 4)) {
            throw ApiException.conflict("The database of this service is in memory: there is nothing to back up.");
        }
        path = path.replaceFirst("(?i)^file:", "");
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        if (name.isEmpty() || !NAME.matcher(name).matches()) {
            throw new IllegalStateException("No database file name in " + url);
        }
        return name;
    }

    /** Every table as of one moment, as SQL: in one serializable transaction, so nothing waits for it. */
    private static void export(Connection c, Path script) throws SQLException {
        boolean autoCommit = c.getAutoCommit();
        int isolation = c.getTransactionIsolation();
        c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        c.setAutoCommit(false);
        try (Statement s = c.createStatement()) {
            s.execute("script to " + literal(script));
        } finally {
            c.rollback();
            c.setAutoCommit(autoCommit);
            c.setTransactionIsolation(isolation);
        }
    }

    /** A new database file from the SQL, closed when done (H2 closes it with its last connection). */
    private void load(Path script, Path building) throws SQLException {
        try (Connection copy = DriverManager.getConnection("jdbc:h2:file:" + building, username, password);
                Statement s = copy.createStatement()) {
            s.execute("runscript from " + literal(script));
        }
    }

    private static String literal(Path path) {
        return "'" + path.toString().replace("'", "''") + "'";
    }

    private void record(String name, String details, AuditOutcome outcome) {
        AuditLogger logger = audit.get();
        if (logger == null) return;
        try {
            logger.record(null, "BACKUP", name, details, outcome);
        } catch (RuntimeException ignored) {
            // the backup's answer says what happened; the audit trail is a copy of it
        }
    }

    private static void ownerOnly(Path path, String permissions) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        }
    }
}
