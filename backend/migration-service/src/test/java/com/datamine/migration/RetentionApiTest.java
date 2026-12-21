package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.InternalKeyFilter;
import com.datamine.common.security.Permission;
import com.datamine.migration.ApiClient.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * migration-service's retention rules on its real tables: old logs, runs, data compares, Spring Batch records,
 * webhook deliveries and notifications are archived and removed; a migration's last run and compare, its current
 * Spring Batch job, unfinished jobs, waiting deliveries and anything new stay. And the online backup of its H2
 * database, for the internal key only.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            // a new database each run: the file stays in target/
            "spring.datasource.url=jdbc:h2:file:./target/retention-api-test/db/migrations-${random.uuid};DB_CLOSE_ON_EXIT=FALSE",
            "datamine.audit.enabled=false",
            "datamine.migration.schedule-poll=0",
            "datamine.notify.webhook-poll=0",
            "datamine.retention.at=off",
            "datamine.retention.archive-dir=target/retention-api-test/archive",
            "datamine.backup.dir=target/retention-api-test/backups"
        })
class RetentionApiTest {

    private static final Instant OLD = Instant.now().minus(Duration.ofDays(400));
    private static final Instant NEW = Instant.now().minus(Duration.ofDays(1));

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Value("${datamine.security.internal-key}")
    String internalKey;

    ApiClient api;
    String monitor;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        monitor = ApiClient.token("monitor", Permission.SYSTEM_MONITOR);
    }

    @Test
    void oldRecordsAreArchivedAndRemovedAndWhatMustStayStays() throws Exception {
        logs();
        runs();
        comparisons();
        long removedInstance = batch();
        deliveries();
        notifications();

        Response refused = api.call(
                HttpMethod.POST,
                "/api/migrations/retention/run",
                null,
                ApiClient.token("ops", Permission.MIGRATION_RUN));
        assertThat(refused.status()).isEqualTo(403);

        JsonNode status = api.call(HttpMethod.GET, "/api/migrations/retention", null, monitor)
                .body();
        assertThat(status.get("service").asString()).isEqualTo("migration-service");
        assertThat(status.get("at").isNull()).isTrue();
        assertThat(names(status.get("rules"), "name"))
                .containsExactly("logs", "runs", "batch", "deliveries", "notifications");
        assertThat(names(status.get("rules"), "keep"))
                .containsExactly("90 days", "365 days", "30 days", "30 days", "90 days");
        assertThat(names(status.get("rules"), "setting"))
                .containsExactly(
                        "DATAMINE_KEEP_LOGS",
                        "DATAMINE_KEEP_RUNS",
                        "DATAMINE_KEEP_BATCH",
                        "DATAMINE_KEEP_DELIVERIES",
                        "DATAMINE_KEEP_NOTIFICATIONS");
        assertThat(status.get("last").isNull()).isTrue();

        Response run = api.call(HttpMethod.POST, "/api/migrations/retention/run", null, monitor);
        assertThat(run.status()).isEqualTo(200);
        assertThat(run.body().get("by").asString()).isEqualTo("monitor");
        Map<String, JsonNode> results = new LinkedHashMap<>();
        run.body().get("results").forEach(r -> results.put(r.get("rule").asString(), r));
        results.values()
                .forEach(r ->
                        assertThat(r.get("error").isNull()).as(r.toString()).isTrue());

        // logs: the old ones
        assertThat(results.get("logs").get("removed").asLong()).isEqualTo(3);
        assertThat(jdbc.queryForList("select message from migration_log order by id", String.class))
                .containsExactly("new 1", "new 2");

        // runs and compares: old ones, but each migration's last, however old
        assertThat(results.get("runs").get("tables").get("migration_run").asLong())
                .isEqualTo(1);
        assertThat(results.get("runs").get("tables").get("comparison").asLong()).isEqualTo(1);
        assertThat(results.get("runs").get("tables").get("comparison_table").asLong())
                .isEqualTo(2);
        assertThat(jdbc.queryForList("select message from migration_run order by id", String.class))
                .containsExactly("m1 last", "m2 new");
        assertThat(jdbc.queryForList("select started_by from comparison order by id", String.class))
                .containsExactly("m1 last");
        assertThat(jdbc.queryForObject("select count(*) from comparison_table", Long.class))
                .isEqualTo(1);

        // Spring Batch: the finished old job whole; not a migration's current one, not one still running, not new
        assertThat(results.get("batch").get("tables").get("batch_job_instance").asLong())
                .isEqualTo(1);
        assertThat(results.get("batch").get("tables").get("batch_job_execution").asLong())
                .isEqualTo(1);
        assertThat(results.get("batch")
                        .get("tables")
                        .get("batch_step_execution_context")
                        .asLong())
                .isEqualTo(2);
        assertThat(jdbc.queryForList("select JOB_INSTANCE_ID from BATCH_JOB_INSTANCE order by 1", Long.class))
                .containsExactly(2L, 3L, 4L)
                .doesNotContain(removedInstance);
        // what is left: executions 2, 3 and 4, with their own parameters, contexts and steps
        assertThat(jdbc.queryForObject("select count(*) from BATCH_JOB_EXECUTION", Long.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from BATCH_JOB_EXECUTION_PARAMS", Long.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from BATCH_JOB_EXECUTION_CONTEXT", Long.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForList("select STEP_EXECUTION_ID from BATCH_STEP_EXECUTION order by 1", Long.class))
                .containsExactly(3L, 4L);
        assertThat(jdbc.queryForList(
                        "select STEP_EXECUTION_ID from BATCH_STEP_EXECUTION_CONTEXT order by 1", Long.class))
                .containsExactly(3L, 4L);

        // deliveries: delivered or given up; never one that still waits
        assertThat(results.get("deliveries").get("removed").asLong()).isEqualTo(2);
        assertThat(jdbc.queryForList("select status from webhook_delivery order by id", String.class))
                .containsExactly("RETRYING", "DELIVERED");

        assertThat(results.get("notifications").get("removed").asLong()).isEqualTo(1);
        assertThat(jdbc.queryForList("select title from notification", String.class))
                .containsExactly("new");

        // the archive, a file per rule
        Path archive = Path.of("target/retention-api-test/archive/migration-service");
        for (String rule : List.of("logs", "runs", "batch", "deliveries", "notifications")) {
            assertThat(archive.resolve(results.get(rule).get("archive").asString()))
                    .exists();
        }
        JsonNode again = api.call(HttpMethod.GET, "/api/migrations/retention", null, monitor)
                .body();
        assertThat(again.get("last").get("trigger").asString()).isEqualTo("admin");
        assertThat(again.get("archiveFolder").asString())
                .isEqualTo(archive.toAbsolutePath().normalize().toString());
    }

    @Test
    void theBackupOfTheDatabaseIsForTheInternalKeyOnly() {
        String name = "datamine-test-" + System.nanoTime();
        assertThat(api.call(HttpMethod.POST, "/internal/backup?name=" + name, null, ApiClient.admin())
                        .status())
                .isEqualTo(403);
        assertThat(api.call(
                                HttpMethod.POST,
                                "/internal/backup?name=" + name,
                                null,
                                null,
                                Map.of(InternalKeyFilter.HEADER, "not-the-key"))
                        .status())
                .isEqualTo(403);

        Response made = api.call(
                HttpMethod.POST,
                "/internal/backup?name=" + name,
                null,
                null,
                Map.of(InternalKeyFilter.HEADER, internalKey));

        assertThat(made.status()).isEqualTo(200);
        String file = made.body().get("file").asString();
        assertThat(file).startsWith("migrations-").endsWith(".mv.db");
        assertThat(Path.of("target/retention-api-test/backups", name, file)).exists();
        assertThat(Files.isRegularFile(Path.of(made.body().get("folder").asString(), file)))
                .isTrue();
    }

    private void logs() {
        for (int i = 1; i <= 3; i++) log(OLD, "old " + i);
        log(NEW, "new 1");
        log(NEW, "new 2");
    }

    private void log(Instant at, String message) {
        jdbc.update(
                "insert into migration_log (logged_at, migration_id, log_level, message) values (?, 1, 'INFO', ?)",
                tz(at),
                message);
    }

    private void runs() {
        run(1, OLD, "m1 old");
        run(1, OLD, "m1 last");
        run(2, NEW, "m2 new");
    }

    private void run(long migration, Instant at, String message) {
        jdbc.update(
                "insert into migration_run (attempt_count, table_count, tables_completed, warnings, active_ms,"
                        + " migration_id, rows_read, rows_skipped, rows_updated, rows_written, started_at, ended_at,"
                        + " trigger, outcome, message) values (1, 1, 1, 0, 10, ?, 0, 0, 0, 0, ?, ?, 'MANUAL',"
                        + " 'COMPLETED', ?)",
                migration,
                tz(at),
                tz(at.plusSeconds(60)),
                message);
    }

    private void comparisons() {
        long old = comparison(OLD, "m1 old");
        comparisonTable(old, 1);
        comparisonTable(old, 2);
        comparisonTable(comparison(OLD, "m1 last"), 1);
    }

    private long comparison(Instant at, String marker) {
        jdbc.update(
                "insert into comparison (after_run, run_number, table_count, tables_different, tables_equal,"
                        + " tables_failed, migration_id, rows_compared, rows_different, rows_extra, rows_matching,"
                        + " rows_missing, rows_skipped, started_at, ended_at, status, started_by)"
                        + " values (false, 1, 1, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0, ?, ?, 'EQUAL', ?)",
                tz(at),
                tz(at.plusSeconds(60)),
                marker);
        return jdbc.queryForObject("select max(id) from comparison", Long.class);
    }

    private void comparisonTable(long comparison, int position) {
        jdbc.update(
                "insert into comparison_table (position, comparison_id, different, extra, matching, missing,"
                        + " rows_read, skipped, source_rows, target_rows, status, source_table, target_table)"
                        + " values (?, ?, 0, 0, 0, 0, 0, 0, 0, 0, 'EQUAL', 'a', 'a')",
                position,
                comparison);
    }

    /**
     * Four Spring Batch jobs: 1 finished 40 days ago (removed), 2 as old but migration 7's current job, 3 with an
     * execution still running, 4 new. Returns the id of the one to be removed.
     */
    private long batch() {
        LocalDateTime old = LocalDateTime.ofInstant(Instant.now().minus(Duration.ofDays(40)), ZoneId.systemDefault());
        LocalDateTime recent = LocalDateTime.ofInstant(NEW, ZoneId.systemDefault());
        instance(1);
        execution(1, 1, old, old);
        step(1, 1, old);
        step(2, 1, old);
        instance(2);
        execution(2, 2, old, old);
        step(3, 2, old);
        instance(3);
        execution(3, 3, old, null);
        instance(4);
        execution(4, 4, recent, recent);
        step(4, 4, recent);
        jdbc.update(
                "insert into migration (warnings, created_at, source_type, target_type, status, source_connection_id,"
                        + " target_connection_id, created_by, name, source_connection_name, target_connection_name,"
                        + " source_schema, target_schema, job_execution_id) values (0, ?, 'POSTGRESQL', 'POSTGRESQL',"
                        + " 'FAILED', 'a', 'b', 'admin', 'Current job', 'A', 'B', 'public', 'public', 2)",
                tz(OLD));
        return 1;
    }

    private void instance(long id) {
        jdbc.update(
                "insert into BATCH_JOB_INSTANCE (JOB_INSTANCE_ID, VERSION, JOB_NAME, JOB_KEY) values (?, 0, 'migration', ?)",
                id,
                "key-" + id);
    }

    private void execution(long id, long instance, LocalDateTime start, LocalDateTime end) {
        jdbc.update(
                "insert into BATCH_JOB_EXECUTION (JOB_EXECUTION_ID, VERSION, JOB_INSTANCE_ID, CREATE_TIME, START_TIME,"
                        + " END_TIME, STATUS) values (?, 1, ?, ?, ?, ?, ?)",
                id,
                instance,
                Timestamp.valueOf(start),
                Timestamp.valueOf(start),
                end == null ? null : Timestamp.valueOf(end),
                end == null ? "STARTED" : "COMPLETED");
        jdbc.update(
                "insert into BATCH_JOB_EXECUTION_PARAMS (JOB_EXECUTION_ID, PARAMETER_NAME, PARAMETER_TYPE,"
                        + " PARAMETER_VALUE, IDENTIFYING) values (?, 'migrationId', 'java.lang.Long', '7', 'Y')",
                id);
        jdbc.update("insert into BATCH_JOB_EXECUTION_CONTEXT (JOB_EXECUTION_ID, SHORT_CONTEXT) values (?, '{}')", id);
    }

    private void step(long id, long execution, LocalDateTime start) {
        jdbc.update(
                "insert into BATCH_STEP_EXECUTION (STEP_EXECUTION_ID, VERSION, STEP_NAME, JOB_EXECUTION_ID,"
                        + " CREATE_TIME, START_TIME, END_TIME, STATUS) values (?, 1, 'copy', ?, ?, ?, ?, 'COMPLETED')",
                id,
                execution,
                Timestamp.valueOf(start),
                Timestamp.valueOf(start),
                Timestamp.valueOf(start));
        jdbc.update("insert into BATCH_STEP_EXECUTION_CONTEXT (STEP_EXECUTION_ID, SHORT_CONTEXT) values (?, '{}')", id);
    }

    private void deliveries() {
        delivery(OLD, "DELIVERED");
        delivery(OLD, "FAILED");
        delivery(OLD, "RETRYING");
        delivery(NEW, "DELIVERED");
    }

    private void delivery(Instant at, String status) {
        jdbc.update(
                "insert into webhook_delivery (attempts, created_at, webhook_id, status, event_id, event_type, payload)"
                        + " values (1, ?, 1, ?, ?, 'migration.completed', '{}')",
                tz(at),
                status,
                UUID.randomUUID().toString());
    }

    private void notifications() {
        notification(OLD, "old");
        notification(NEW, "new");
    }

    private void notification(Instant at, String title) {
        jdbc.update(
                "insert into notification (created_at, level, type, recipient, title) values (?, 'INFO',"
                        + " 'RUN_COMPLETED', 'admin', ?)",
                tz(at),
                title);
    }

    private static OffsetDateTime tz(Instant at) {
        return OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
    }

    private static List<String> names(JsonNode array, String field) {
        List<String> names = new ArrayList<>();
        array.forEach(n -> names.add(n.get(field).asString()));
        return names;
    }
}
