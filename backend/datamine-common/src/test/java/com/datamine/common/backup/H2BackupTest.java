package com.datamine.common.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.common.audit.AuditEntry;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.ApiException;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.http.HttpStatus;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** A copy of a running service's H2 database, made while it is in use, that opens as the database it copied. */
class H2BackupTest {

    private static final String USER = "sa";
    private static final String PASSWORD = "fixture-h2-password";

    @TempDir
    Path dir;

    private final List<AuditEntry> audited = new ArrayList<>();

    private JdbcDataSource database(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        ds.setUser(USER);
        ds.setPassword(PASSWORD);
        return ds;
    }

    private H2Backup backup(DataSource ds) {
        return new H2Backup(ds, dir.resolve("backups"), "auth-service", this::audit, USER, PASSWORD);
    }

    @Test
    void aCopyWhileTheDatabaseIsOpenHoldsItsData() throws Exception {
        JdbcDataSource ds = database("jdbc:h2:file:" + dir.resolve("data/auth") + ";DB_CLOSE_ON_EXIT=FALSE");
        try (Connection open = ds.getConnection();
                Statement st = open.createStatement();
                Connection other = ds.getConnection();
                Statement unfinished = other.createStatement()) {
            st.execute("create table app_user (id bigint primary key, username varchar(50), photo blob)");
            st.execute("insert into app_user values (1, 'ada', X'cafe'), (2, 'bob', null)");
            st.execute("create sequence audit_seq start with 40");
            st.execute("select next value for audit_seq");
            // a write not committed when the copy is made: the copy does not wait for it, and does not have it
            other.setAutoCommit(false);
            unfinished.execute("insert into app_user values (9, 'eve', null)");

            H2Backup.Result result = backup(ds).backup("datamine-20261221-120000");
            other.commit();

            assertThat(result.database()).isEqualTo("H2");
            assertThat(result.file()).isEqualTo("auth.mv.db");
            Path copy = dir.resolve("backups/datamine-20261221-120000/auth.mv.db");
            assertThat(copy).exists().hasSize(result.bytes());
            assertThat(result.folder()).isEqualTo(copy.getParent().toString());
            // only the database file is left in the folder: the SQL it was made from is gone
            try (Stream<Path> files = Files.list(copy.getParent())) {
                assertThat(files).containsExactly(copy);
            }
            if (copy.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)))
                        .isEqualTo("rw-------");
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("backups"))))
                        .isEqualTo("rwx------");
            }
            // written after the copy: not in it
            st.execute("insert into app_user values (3, 'cy', null)");
        }

        // the service signs in to the copy as to its database
        JdbcDataSource restored = database("jdbc:h2:file:" + dir.resolve("backups/datamine-20261221-120000/auth"));
        try (Connection c = restored.getConnection();
                Statement st = c.createStatement()) {
            List<String> names = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("select username, photo from app_user order by id")) {
                while (rs.next()) names.add(rs.getString(1) + (rs.getBytes(2) == null ? "" : " with a photo"));
            }
            assertThat(names).containsExactly("ada with a photo", "bob");
            try (ResultSet rs = st.executeQuery("select next value for audit_seq")) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(41);
            }
        }
        assertThat(audited).singleElement().satisfies(e -> {
            assertThat(e.action()).isEqualTo("BACKUP");
            assertThat(e.target()).isEqualTo("datamine-20261221-120000");
            assertThat(e.outcome()).isEqualTo(AuditOutcome.SUCCESS);
            assertThat(e.details()).startsWith("copied auth.mv.db (");
        });
    }

    @Test
    void theConnectionGoesBackAsItCame() throws Exception {
        JdbcDataSource ds = database("jdbc:h2:file:" + dir.resolve("data/auth"));
        try (Connection one = ds.getConnection()) {
            one.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            // a pool's connection: the backup closes its handle, the connection stays open
            Connection handle = (Connection) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if (method.getName().equals("close")) return null;
                        return method.invoke(one, args);
                    });
            DataSource pool = (DataSource) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {DataSource.class},
                    (proxy, method, args) -> method.getName().equals("getConnection") ? handle : null);
            backup(pool).backup("datamine-1");
            assertThat(one.getAutoCommit()).isTrue();
            assertThat(one.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        }
        assertThat(dir.resolve("backups/datamine-1/auth.mv.db")).exists();
    }

    @Test
    void theDatabasesNameComesFromItsAddress() {
        assertThat(H2Backup.fileName("jdbc:h2:file:/app/data/auth;DB_CLOSE_ON_EXIT=FALSE"))
                .isEqualTo("auth");
        assertThat(H2Backup.fileName("jdbc:h2:file:C:\\DataMine\\.runtime\\data\\migrations;LOCK_TIMEOUT=10000"))
                .isEqualTo("migrations");
        assertThat(H2Backup.fileName("jdbc:h2:./.runtime/data/schema")).isEqualTo("schema");
        assertThatThrownBy(() -> H2Backup.fileName("jdbc:h2:mem:test"))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void aBackupsNameCannotLeaveTheBackupFolder() {
        H2Backup backup = backup(database("jdbc:h2:mem:names"));
        for (String name : new String[] {null, "", "../outside", "a/b", "a\\\\b", ".hidden", "x..y", "a b"}) {
            assertThatThrownBy(() -> backup.backup(name))
                    .as(String.valueOf(name))
                    .isInstanceOfSatisfying(
                            ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThat(dir.resolve("backups")).doesNotExist();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DATAMINE_IT_PG_HOST", matches = ".+")
    void postgresIsBackedUpWithItsOwnTools() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {System.getenv("DATAMINE_IT_PG_HOST")});
        ds.setPortNumbers(new int[] {Integer.parseInt(System.getenv().getOrDefault("DATAMINE_IT_PG_PORT", "5432"))});
        ds.setDatabaseName(System.getenv().getOrDefault("DATAMINE_IT_PG_DB", "sample"));
        ds.setUser(System.getenv().getOrDefault("DATAMINE_IT_PG_USER", "datamine"));
        ds.setPassword(System.getenv().getOrDefault("DATAMINE_IT_PG_PASSWORD", ""));
        H2Backup backup = backup(ds);
        assertThatThrownBy(() -> backup.backup("datamine-1")).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getMessage()).contains("is PostgreSQL", "backup service of compose.yml");
        });
    }

    private AuditLogger audit() {
        return new AuditLogger(audited::add, "auth-service");
    }
}
