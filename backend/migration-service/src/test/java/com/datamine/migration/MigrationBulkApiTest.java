package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.dialect.DatabaseType;
import com.datamine.migration.ApiClient.Response;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.repository.MigrationRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;

/**
 * The migrations list's engine and connection filters, and one action on several migrations, over the real API.
 * Runs use a database that does not answer, so they start and then fail quickly.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-bulk-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.connect-timeout=3s",
            "datamine.migration.schedule-poll=0"
        })
class MigrationBulkApiTest {

    static final FakeServices FAKE = FakeServices.start();

    static {
        FAKE.put("down", "Down PG", "POSTGRESQL", "127.0.0.1", 1, "app", "u", "p");
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("datamine.connections.service-url", FAKE::url);
        registry.add("datamine.migration.schema-service-url", FAKE::url);
    }

    @LocalServerPort
    int port;

    @Autowired
    MigrationRepository migrations;

    ApiClient api;
    String admin;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    @Test
    void theListFiltersByEngineAndByConnection() {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        long oracleToPg = migration("o2p " + tag, "ora-1", DatabaseType.ORACLE, "pg-1", DatabaseType.POSTGRESQL);
        long pgToDb2 = migration("p2d " + tag, "pg-1", DatabaseType.POSTGRESQL, "db2-1", DatabaseType.DB2);
        long mssqlToDb2 = migration("m2d " + tag, "mss-1", DatabaseType.SQLSERVER, "db2-2", DatabaseType.DB2);

        assertThat(ids("engine=oracle&search=" + tag)).containsExactly(oracleToPg);
        assertThat(ids("engine=DB2&search=" + tag)).containsExactlyInAnyOrder(pgToDb2, mssqlToDb2);
        assertThat(ids("engine=POSTGRESQL&search=" + tag)).containsExactlyInAnyOrder(oracleToPg, pgToDb2);
        // a connection on either side
        assertThat(ids("connection=pg-1&search=" + tag)).containsExactlyInAnyOrder(oracleToPg, pgToDb2);
        assertThat(ids("connection=db2-2&engine=SQLSERVER&search=" + tag)).containsExactly(mssqlToDb2);
        assertThat(ids("connection=db2-2&engine=ORACLE&search=" + tag)).isEmpty();

        Response unknown = api.call(HttpMethod.GET, "/api/migrations?engine=mysql", null, admin);
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.detail()).isEqualTo("Unknown engine 'mysql': use ORACLE, SQLSERVER, POSTGRESQL or DB2");
    }

    @Test
    void eachMigrationGetsItsOwnResult() {
        long a = migration("bulk a");
        long b = migration("bulk b");
        long c = migration("bulk c");

        // a draft cannot be stopped, an unknown migration is not found: neither stops the other
        JsonNode stop = bulk(admin, "STOP", List.of(a, 999_999L)).body();
        assertThat(stop.get("action").asString()).isEqualTo("STOP");
        assertThat(stop.get("succeeded").asInt()).isZero();
        assertThat(stop.get("failed").asInt()).isEqualTo(2);
        JsonNode first = stop.get("results").get(0);
        assertThat(first.get("id").asLong()).isEqualTo(a);
        assertThat(first.get("name").asString()).startsWith("bulk a");
        assertThat(first.get("ok").asBoolean()).isFalse();
        assertThat(first.get("status").asString()).isEqualTo("DRAFT");
        assertThat(first.get("message").asString())
                .isEqualTo("Only a queued or running migration can be stopped (this one is DRAFT)");
        JsonNode missing = stop.get("results").get(1);
        assertThat(missing.get("name").isNull()).isTrue();
        assertThat(missing.get("message").asString()).isEqualTo("Migration 999999 was not found");

        // a draft cannot be resumed: it has never run
        JsonNode resume =
                bulk(admin, "RESUME", List.of(a)).body().get("results").get(0);
        assertThat(resume.get("ok").asBoolean()).isFalse();
        assertThat(resume.get("message").asString()).startsWith("Only a failed or stopped run can be resumed");

        // each id once, in the order asked
        JsonNode delete = bulk(admin, "DELETE", List.of(b, a, b, 999_999L)).body();
        assertThat(delete.get("succeeded").asInt()).isEqualTo(2);
        assertThat(delete.get("failed").asInt()).isEqualTo(1);
        List<Long> order = new ArrayList<>();
        for (JsonNode r : delete.get("results")) order.add(r.get("id").asLong());
        assertThat(order).containsExactly(b, a, 999_999L);
        assertThat(delete.get("results").get(0).get("status").isNull()).isTrue();
        assertThat(migrations.existsById(a)).isFalse();
        assertThat(migrations.existsById(b)).isFalse();
        assertThat(migrations.existsById(c)).isTrue();
    }

    @Test
    void startAndResumeRunEachMigrationAsItsOwnButtonWould() {
        long a = migration("bulk run a");
        long b = migration("bulk run b");

        JsonNode started = bulk(admin, "START", List.of(a, b)).body();
        assertThat(started.get("succeeded").asInt()).isEqualTo(2);
        for (JsonNode r : started.get("results")) {
            assertThat(Set.of("QUEUED", "RUNNING")).contains(r.get("status").asString());
        }
        // the database does not answer, so both runs fail
        waitFor(a, "FAILED");
        waitFor(b, "FAILED");

        // a failed run resumes where it left off: the same run, a second attempt
        JsonNode resumed =
                bulk(admin, "RESUME", List.of(a)).body().get("results").get(0);
        assertThat(resumed.get("ok").asBoolean()).isTrue();
        waitFor(a, "FAILED");
        assertThat(get(a).get("run").asInt()).isEqualTo(1);
        assertThat(get(a).get("attempt").asInt()).isEqualTo(2);
    }

    @Test
    void bulkActionsNeedThePermissionsOfTheirOwnButtons() {
        long a = migration("bulk perm");

        String viewer = ApiClient.token("viewer", Permission.MIGRATION_READ);
        assertThat(bulk(viewer, "DELETE", List.of(a)).status()).isEqualTo(403);

        // stop and delete need "run migrations"; start and resume also "use connections"
        String operator = ApiClient.token("operator", Permission.MIGRATION_READ, Permission.MIGRATION_RUN);
        Response start = bulk(operator, "START", List.of(a));
        assertThat(start.status()).isEqualTo(403);
        assertThat(start.detail())
                .isEqualTo("Starting or resuming migrations also needs the permission to use connections");
        assertThat(bulk(operator, "RESUME", List.of(a)).status()).isEqualTo(403);
        assertThat(get(a).get("status").asString()).isEqualTo("DRAFT");
        assertThat(bulk(operator, "DELETE", List.of(a)).body().get("succeeded").asInt())
                .isEqualTo(1);

        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/migrations/bulk",
                                Map.of("action", "DELETE", "ids", List.of(a)),
                                null)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void requestsAreChecked() {
        Response none = api.call(HttpMethod.POST, "/api/migrations/bulk", Map.of("ids", List.of(1)), admin);
        assertThat(none.status()).isEqualTo(400);
        assertThat(none.error("action")).isEqualTo("Choose start, resume, stop or delete");

        Response empty = bulk(admin, "DELETE", List.of());
        assertThat(empty.status()).isEqualTo(400);
        assertThat(empty.error("ids")).isEqualTo("Choose 1 to 100 migrations");

        List<Long> many = LongStream.rangeClosed(1, 101).boxed().toList();
        assertThat(bulk(admin, "DELETE", many).error("ids")).isEqualTo("Choose 1 to 100 migrations");
    }

    // ------------------------------------------------------------------ helpers

    private Response bulk(String token, String action, List<Long> ids) {
        return api.call(HttpMethod.POST, "/api/migrations/bulk", Map.of("action", action, "ids", ids), token);
    }

    private List<Long> ids(String query) {
        Response r = api.call(HttpMethod.GET, "/api/migrations?size=50&" + query, null, admin);
        assertThat(r.status()).isEqualTo(200);
        List<Long> ids = new ArrayList<>();
        for (JsonNode m : r.body().get("content")) ids.add(m.get("id").asLong());
        return ids;
    }

    private JsonNode get(long id) {
        return api.call(HttpMethod.GET, "/api/migrations/" + id, null, admin).body();
    }

    private void waitFor(long id, String status) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (!status.equals(get(id).get("status").asString()) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(get(id).get("status").asString()).isEqualTo(status);
    }

    private long migration(String name) {
        return migration(name, "down", DatabaseType.POSTGRESQL, "down", DatabaseType.POSTGRESQL);
    }

    /** A migration of one table, saved as it would be created (creating one through the API needs a database). */
    private long migration(
            String name, String sourceId, DatabaseType sourceType, String targetId, DatabaseType targetType) {
        Migration m = new Migration(
                name + " " + UUID.randomUUID().toString().substring(0, 6),
                null,
                sourceId,
                "Down PG",
                sourceType,
                "public",
                targetId,
                "Down PG",
                targetType,
                "copy",
                new MigrationOptionsDto(null, null, null, null, null, null, null, null, null, null, null, null)
                        .toOptions(),
                "admin",
                Instant.now());
        m.addTable(new TableTask("orders", "orders", null, null, null, null, false, null));
        return migrations.saveAndFlush(m).getId();
    }
}
