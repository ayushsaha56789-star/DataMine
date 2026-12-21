package com.datamine.common.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.common.audit.AuditEntry;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.retention.Retention.RetentionRun;
import com.datamine.common.retention.Retention.RuleResult;
import com.datamine.common.retention.Rows.Child;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * The clean-up: what is older than its setting is archived, then removed, in batches, with the rows that belong to
 * it; what is newer, or excluded by its rule, stays. On H2, and on PostgreSQL when DATAMINE_IT_PG_HOST is set.
 */
class RetentionTest {

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    @TempDir
    Path archive;

    private final List<AuditEntry> audited = new ArrayList<>();

    @Test
    void oldRecordsAreArchivedThenRemovedOnH2() throws Exception {
        cleanUp(h2());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DATAMINE_IT_PG_HOST", matches = ".+")
    void oldRecordsAreArchivedThenRemovedOnPostgres() throws Exception {
        String schema = "retention_test";
        try (Connection c = postgres(null).getConnection();
                Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            st.execute("CREATE SCHEMA " + schema);
        }
        try {
            cleanUp(postgres(schema));
        } finally {
            try (Connection c = postgres(null).getConnection();
                    Statement st = c.createStatement()) {
                st.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private void cleanUp(DataSource ds) throws Exception {
        tables(ds);
        Retention retention = retention(ds, Map.of("events", "30", "runs", "30d", "waits", "1h", "jobs", "30d"), true);

        RetentionRun run = retention.run("admin", "ada");

        // events: 1,200 old ones in three batches, five newer stay
        RuleResult events = result(run, "events");
        assertThat(events.removed()).isEqualTo(1200);
        assertThat(events.error()).isNull();
        assertThat(events.cutoff()).isEqualTo(NOW.minus(Duration.ofDays(30)));
        assertThat(count(ds, "event")).isEqualTo(5);
        assertThat(ids(ds, "select id from event order by id")).containsExactly(2001L, 2002L, 2003L, 2004L, 2005L);
        List<JsonNode> lines = archived(events);
        assertThat(lines).hasSize(1200);
        assertThat(lines.get(0).get("table").asString()).isEqualTo("event");
        assertThat(lines.get(0).get("row").get("id").asLong()).isEqualTo(1);
        assertThat(lines.get(0).get("row").get("note").asString()).isEqualTo("old 1");
        assertThat(Instant.parse(lines.get(0).get("row").get("at").asString()))
                .isEqualTo(NOW.minus(Duration.ofDays(40)));

        // runs: the old finished ones with their lines and the lines' parts; not each owner's last run, and not a
        // run without an end
        RuleResult runs = result(run, "runs");
        assertThat(runs.tables())
                .containsExactlyInAnyOrderEntriesOf(Map.of("run", 2L, "run_line", 500L, "line_part", 50L));
        assertThat(runs.removed()).isEqualTo(552);
        assertThat(ids(ds, "select id from run order by id")).containsExactly(3L, 4L, 5L);
        assertThat(count(ds, "run_line")).isEqualTo(10);
        assertThat(count(ds, "line_part")).isZero();
        assertThat(archived(runs))
                .hasSize(552)
                .extracting(n -> n.get("table").asString())
                .contains("run", "run_line", "line_part");

        // a composite key
        RuleResult waits = result(run, "waits");
        assertThat(waits.removed()).isEqualTo(3);
        assertThat(count(ds, "waits")).isEqualTo(1);

        // a timestamp without time zone, written in this computer's zone (Spring Batch's tables)
        assertThat(result(run, "jobs").removed()).isEqualTo(2);
        assertThat(ids(ds, "select id from job")).containsExactly(3L);

        // kept for ever: nothing looked at, no archive
        RuleResult forever = result(run, "forever");
        assertThat(forever.keep()).isEqualTo("forever");
        assertThat(forever.removed()).isZero();
        assertThat(forever.archive()).isNull();
        assertThat(count(ds, "keepsake")).isEqualTo(1);

        // the archive's folder and files are the owner's alone
        Path folder = archive.resolve("test-service");
        if (folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)))
                    .isEqualTo("rwx------");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve(events.archive()))))
                    .isEqualTo("rw-------");
        }

        // the audit trail says who, what and where
        assertThat(audited).hasSize(1);
        assertThat(audited.get(0).username()).isEqualTo("ada");
        assertThat(audited.get(0).action()).isEqualTo("RETENTION_CLEANUP");
        assertThat(audited.get(0).outcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(audited.get(0).details()).contains("events: 1200 removed, archived in " + events.archive());

        // the status shows the settings and this clean-up
        RetentionStatus status = retention.status();
        assertThat(status.rules())
                .extracting(RetentionStatus.Rule::keep)
                .containsExactly("30 days", "30 days", "1 hour", "30 days", "forever");
        assertThat(status.rules().get(0).setting()).isEqualTo("DATAMINE_KEEP_EVENTS");
        assertThat(status.last()).isSameAs(run);
        assertThat(status.archiveFolder()).isEqualTo(folder.toString());

        // again: nothing left to remove, no new file, nothing audited
        try (Stream<Path> before = Files.list(folder)) {
            long files = before.count();
            RetentionRun again = retention.run("schedule", null);
            assertThat(again.results()).allSatisfy(r -> assertThat(r.removed()).isZero());
            try (Stream<Path> after = Files.list(folder)) {
                assertThat(after.count()).isEqualTo(files);
            }
        }
        assertThat(audited).hasSize(1);
    }

    @Test
    void withoutTheArchiveRecordsAreOnlyRemoved() throws Exception {
        DataSource ds = h2();
        tables(ds);
        RetentionRun run = retention(ds, Map.of("events", "30d"), false).run("admin", "ada");
        assertThat(result(run, "events").removed()).isEqualTo(1200);
        assertThat(result(run, "events").archive()).isNull();
        assertThat(count(ds, "event")).isEqualTo(5);
        assertThat(archive).isEmptyDirectory();
    }

    @Test
    void aRuleThatFailsIsReportedAndTheOthersRun() throws Exception {
        DataSource ds = h2();
        tables(ds);
        RetentionRule broken = RetentionRule.of("broken", "Broken", Rows.of("no_such_table", "id", "at < ?"));
        RetentionRule events = RetentionRule.of("events", "Events", Rows.of("event", "id", "at < ?"));
        Map<String, Keep> keep = Map.of("broken", Keep.parse("x", "1d"), "events", Keep.parse("x", "30d"));
        Retention retention = new Retention(
                ds,
                List.of(broken, events),
                new RetentionSettings(keep, LocalTime.of(3, 30), true, archive, ZONE),
                "test-service",
                this::audit,
                Clock.fixed(NOW, ZoneOffset.UTC));

        RetentionRun run = retention.run("admin", "ada");

        assertThat(result(run, "broken").error()).containsIgnoringCase("no_such_table");
        assertThat(result(run, "events").removed()).isEqualTo(1200);
        assertThat(audited).singleElement().satisfies(e -> {
            assertThat(e.outcome()).isEqualTo(AuditOutcome.FAILURE);
            assertThat(e.details()).contains("broken: 0 removed, stopped:");
        });
    }

    @Test
    void howLongIsWrittenInDaysHoursOrForever() {
        assertThat(Keep.parse("K", "365").duration()).isEqualTo(Duration.ofDays(365));
        assertThat(Keep.parse("K", "365d").text()).isEqualTo("365 days");
        assertThat(Keep.parse("K", " 90 days ").duration()).isEqualTo(Duration.ofDays(90));
        assertThat(Keep.parse("K", "12h").text()).isEqualTo("12 hours");
        assertThat(Keep.parse("K", "1d").text()).isEqualTo("1 day");
        assertThat(Keep.parse("K", "30m").duration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(Keep.parse("K", "45s").duration()).isEqualTo(Duration.ofSeconds(45));
        for (String forever : List.of("forever", "FOREVER", "off", "never", "0", "0d")) {
            assertThat(Keep.parse("K", forever).forever()).as(forever).isTrue();
        }
        for (String wrong : List.of("", "-5", "1y", "P30D", "30 weeks", "1.5d")) {
            assertThatThrownBy(() -> Keep.parse("DATAMINE_KEEP_LOGS", wrong))
                    .as(wrong)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("DATAMINE_KEEP_LOGS is '" + wrong + "'");
        }
    }

    @Test
    void settingsComeFromTheEnvironment() {
        List<RetentionRule> rules = List.of(
                RetentionRule.of("logs", "Logs", Rows.of("log", "id", "at < ?")),
                RetentionRule.of("audit", "Audit", Rows.of("audit", "id", "at < ?")));
        MockEnvironment env = new MockEnvironment()
                .withProperty("datamine.retention.keep.logs", "90d")
                .withProperty("datamine.retention.at", "4:15")
                .withProperty("datamine.retention.archive", "off")
                .withProperty("datamine.retention.archive-dir", archive.toString());
        RetentionSettings settings = RetentionSettings.from(env, rules);
        assertThat(settings.keep("logs").duration()).isEqualTo(Duration.ofDays(90));
        assertThat(settings.keep("audit").forever()).isTrue();
        assertThat(settings.at()).isEqualTo(LocalTime.of(4, 15));
        assertThat(settings.archive()).isFalse();
        assertThat(settings.archiveDir()).isEqualTo(archive.toAbsolutePath());

        assertThat(RetentionSettings.from(env.withProperty("datamine.retention.at", "off"), rules)
                        .at())
                .isNull();
        assertThatThrownBy(() -> RetentionSettings.from(env.withProperty("datamine.retention.at", "25:00"), rules))
                .hasMessageContaining("DATAMINE_CLEANUP_AT is '25:00'");
        assertThatThrownBy(() -> RetentionSettings.from(
                        env.withProperty("datamine.retention.at", "03:30")
                                .withProperty("datamine.retention.keep.logs", "ninety"),
                        rules))
                .hasMessageContaining("DATAMINE_KEEP_LOGS is 'ninety'");
    }

    @Test
    void theNextCleanUpIsTheNextTimeOfDayInTheZone() {
        Retention retention = new Retention(
                h2(),
                List.of(),
                new RetentionSettings(Map.of(), LocalTime.of(3, 30), true, archive, ZONE),
                "test-service",
                () -> null,
                Clock.fixed(NOW, ZoneOffset.UTC));
        // 12:00 UTC is 17:30 in Kolkata: the next 03:30 there is tomorrow, 22:00 UTC today
        assertThat(retention.nextAt(NOW)).isEqualTo(Instant.parse("2026-12-21T22:00:00Z"));
        // at 21:00 UTC (02:30 there) it is an hour away
        assertThat(retention.nextAt(Instant.parse("2026-12-21T21:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-21T22:00:00Z"));
        // exactly then: the day after
        assertThat(retention.nextAt(Instant.parse("2026-12-21T22:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-22T22:00:00Z"));
    }

    @Test
    void oneCleanUpAtATime() throws Exception {
        DataSource h2 = h2();
        tables(h2);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // a database that keeps the first clean-up waiting until the test lets it go
        DataSource slow = (DataSource) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        inside.countDown();
                        release.await();
                    }
                    try {
                        return method.invoke(h2, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        Retention retention = retention(slow, Map.of("events", "30d"), true);
        Thread first = new Thread(() -> retention.run("schedule", null));
        first.start();
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(retention.status().running()).isTrue();
        assertThatThrownBy(() -> retention.run("admin", "ada"))
                .hasMessageContaining("A clean-up is running already in test-service");

        release.countDown();
        first.join(10_000);
        assertThat(retention.status().running()).isFalse();
        assertThat(retention.status().last().trigger()).isEqualTo("schedule");
        assertThat(result(retention.status().last(), "events").removed()).isEqualTo(1200);
    }

    private Retention retention(DataSource ds, Map<String, String> keep, boolean archiveOn) {
        List<RetentionRule> rules = List.of(
                RetentionRule.of("events", "Events", Rows.of("event", "id", "at < ?")),
                RetentionRule.of(
                        "runs",
                        "Runs",
                        Rows.of("run", "id", "ended_at < ? and id not in (select max(id) from run group by owner_id)")
                                .with(Child.of("run_line", "run_id", "id", Child.of("line_part", "line_id")))),
                RetentionRule.of("waits", "Waits", Rows.keyed("waits", List.of("username", "address"), "at < ?")),
                RetentionRule.of(
                        "jobs", "Jobs", Rows.of("job", "id", "end_time < ?").inLocalTime()),
                RetentionRule.of("forever", "Keepsakes", Rows.of("keepsake", "id", "at < ?")));
        Map<String, Keep> parsed = new HashMap<>();
        keep.forEach((rule, value) -> parsed.put(rule, Keep.parse(rule, value)));
        return new Retention(
                ds,
                rules,
                new RetentionSettings(parsed, LocalTime.of(3, 30), archiveOn, archive, ZONE),
                "test-service",
                this::audit,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AuditLogger audit() {
        return new AuditLogger(audited::add, "test-service");
    }

    private static RuleResult result(RetentionRun run, String rule) {
        return run.results().stream()
                .filter(r -> r.rule().equals(rule))
                .findFirst()
                .orElseThrow();
    }

    private List<JsonNode> archived(RuleResult result) throws IOException {
        Path file = archive.resolve("test-service").resolve(result.archive());
        List<JsonNode> lines = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; )
                lines.add(JsonMapper.builder().build().readTree(line));
        }
        return lines;
    }

    /** The test's tables and rows: old ones (40 days, 2 hours) and new ones (1 day, 10 minutes). */
    private static void tables(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement()) {
            st.execute("create table event (id bigint primary key, at timestamp(6) with time zone not null,"
                    + " note varchar(100))");
            st.execute("create table run (id bigint primary key, owner_id bigint not null,"
                    + " ended_at timestamp(6) with time zone)");
            st.execute("create table run_line (id bigint primary key, run_id bigint not null references run (id),"
                    + " text varchar(100))");
            st.execute("create table line_part (id bigint primary key,"
                    + " line_id bigint not null references run_line (id))");
            st.execute("create table waits (username varchar(50) not null, address varchar(64) not null,"
                    + " at timestamp(6) with time zone not null, primary key (username, address))");
            st.execute("create table job (id bigint primary key, end_time timestamp(6))");
            st.execute("create table keepsake (id bigint primary key, at timestamp(6) with time zone not null)");
        }
        OffsetDateTime old = OffsetDateTime.ofInstant(NOW.minus(Duration.ofDays(40)), ZoneOffset.UTC);
        OffsetDateTime recent = OffsetDateTime.ofInstant(NOW.minus(Duration.ofDays(1)), ZoneOffset.UTC);
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("insert into event values (?, ?, ?)")) {
                for (long i = 1; i <= 1200; i++) add(ps, i, old, "old " + i);
                for (long i = 2001; i <= 2005; i++) add(ps, i, recent, "new " + i);
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into run values (?, ?, ?)")) {
                add(ps, 1L, 1L, old); // removed
                add(ps, 2L, 1L, old); // removed
                add(ps, 3L, 1L, old); // owner 1's last run: kept
                add(ps, 4L, 2L, recent); // new
                add(ps, 5L, 3L, null); // not ended (and owner 3's last)
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into run_line values (?, ?, ?)")) {
                for (long i = 1; i <= 510; i++) add(ps, i, i <= 250 ? 1L : i <= 500 ? 2L : 3L, "line " + i);
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into line_part values (?, ?)")) {
                for (long i = 1; i <= 50; i++) add(ps, i, i * 5);
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into waits values (?, ?, ?)")) {
                OffsetDateTime twoHours = OffsetDateTime.ofInstant(NOW.minus(Duration.ofHours(2)), ZoneOffset.UTC);
                OffsetDateTime tenMinutes = OffsetDateTime.ofInstant(NOW.minus(Duration.ofMinutes(10)), ZoneOffset.UTC);
                add(ps, "ada", "10.0.0.1", twoHours);
                add(ps, "ada", "10.0.0.2", twoHours);
                add(ps, "bob", "10.0.0.1", twoHours);
                add(ps, "bob", "10.0.0.2", tenMinutes);
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into job values (?, ?)")) {
                add(ps, 1L, LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(40)), ZONE));
                add(ps, 2L, LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(31)), ZONE));
                add(ps, 3L, LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(29)), ZONE));
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into keepsake values (?, ?)")) {
                add(ps, 1L, old);
                ps.executeBatch();
            }
        }
    }

    private static void add(PreparedStatement ps, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
        ps.addBatch();
    }

    private static long count(DataSource ds, String table) throws SQLException {
        return ids(ds, "select count(*) from " + table).get(0);
    }

    private static List<Long> ids(DataSource ds, String sql) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) ids.add(rs.getLong(1));
        }
        return ids;
    }

    private static DataSource h2() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:retention-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static PGSimpleDataSource postgres(String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {System.getenv("DATAMINE_IT_PG_HOST")});
        ds.setPortNumbers(new int[] {Integer.parseInt(System.getenv().getOrDefault("DATAMINE_IT_PG_PORT", "5432"))});
        ds.setDatabaseName(System.getenv().getOrDefault("DATAMINE_IT_PG_DB", "sample"));
        ds.setUser(System.getenv().getOrDefault("DATAMINE_IT_PG_USER", "datamine"));
        ds.setPassword(System.getenv().getOrDefault("DATAMINE_IT_PG_PASSWORD", ""));
        if (schema != null) ds.setCurrentSchema(schema);
        return ds;
    }
}
