package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.dialect.DatabaseType;
import com.datamine.migration.ApiClient.Response;
import com.datamine.migration.domain.Comparison;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.repository.ComparisonRepository;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.ScheduleRepository;
import com.datamine.migration.service.ScheduleRunner;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Schedules over the real API and the real scheduler, with auth-service, connection-service and schema-service
 * replaced by a fake. The service's clock is moved forward to make a schedule due, and the scheduler's check is run
 * by hand (its own timer is off). Runs use a database that does not answer, so they start and then fail quickly.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-schedule-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.connect-timeout=3s",
            "datamine.migration.schedule-poll=0"
        })
class ScheduleApiTest {

    static final FakeServices FAKE = FakeServices.start();

    static {
        FAKE.put("down", "Down PG", "POSTGRESQL", "127.0.0.1", 1, "app", "u", "p");
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("datamine.connections.service-url", FAKE::url);
        registry.add("datamine.migration.schema-service-url", FAKE::url);
        registry.add("datamine.migration.auth-service-url", FAKE::url);
    }

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    MovableClock clock;

    @Autowired
    ScheduleRunner runner;

    @Autowired
    MigrationRepository migrations;

    @Autowired
    ScheduleRepository schedules;

    @Autowired
    ComparisonRepository comparisons;

    ApiClient api;
    String admin;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    /** Schedules of other tests must not come due in the next one. */
    @AfterEach
    void removeSchedules() {
        schedules.deleteAll();
    }

    @Test
    void previewDescribesTheRuleAndRefusesBadOnes() {
        String reader = ApiClient.token("reader", Permission.MIGRATION_READ);
        Response preview = api.call(
                HttpMethod.POST,
                "/api/migrations/schedules/preview",
                Map.of("kind", "DAILY", "time", "2:30", "timeZone", "Asia/Kolkata"),
                reader);
        assertThat(preview.status()).as(String.valueOf(preview.body())).isEqualTo(200);
        assertThat(preview.body().get("description").asString()).isEqualTo("Every day at 02:30, Asia/Kolkata time");
        assertThat(preview.body().get("expression").asString()).isEqualTo("0 30 2 * * *");
        assertThat(preview.body().get("timeZone").asString()).isEqualTo("Asia/Kolkata");
        JsonNode next = preview.body().get("nextRuns");
        assertThat(next.size()).isEqualTo(5);
        next.forEach(t -> assertThat(t.asString()).endsWith("T02:30:00+05:30"));

        Response bad = api.call(
                HttpMethod.POST,
                "/api/migrations/schedules/preview",
                Map.of("kind", "HOURLY", "everyHours", 5, "minute", 75, "timeZone", "Mars/Olympus"),
                reader);
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.error("everyHours")).contains("1, 2, 3, 4, 6, 8 or 12");
        assertThat(bad.error("minute")).isEqualTo("Choose a minute from 0 to 59");
        assertThat(bad.error("timeZone")).startsWith("Unknown time zone Mars/Olympus");

        Response tooOften = api.call(
                HttpMethod.POST,
                "/api/migrations/schedules/preview",
                Map.of("kind", "CRON", "cron", "*/30 * * * * *"),
                reader);
        assertThat(tooOften.status()).isEqualTo(400);
        assertThat(tooOften.error("cron")).isEqualTo("A migration can run at most once a minute");
    }

    @Test
    void savingNeedsRunAndUseAndTheScheduleShowsEverywhere() {
        long id = migration("Listed");
        Map<String, Object> daily = Map.of("kind", "DAILY", "time", "04:00", "timeZone", "UTC");
        String path = "/api/migrations/" + id + "/schedule";

        assertThat(api.call(HttpMethod.PUT, path, daily, ApiClient.token("viewer", Permission.MIGRATION_READ))
                        .status())
                .isEqualTo(403);
        assertThat(api.call(
                                HttpMethod.PUT,
                                path,
                                daily,
                                ApiClient.token("runner", Permission.MIGRATION_READ, Permission.MIGRATION_RUN))
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.PUT, "/api/migrations/99999/schedule", daily, admin)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.DELETE, path, null, admin).status()).isEqualTo(404);

        JsonNode saved = save(id, admin, daily);
        assertThat(saved.get("owner").asString()).isEqualTo("admin");
        assertThat(saved.get("updatedBy").asString()).isEqualTo("admin");
        assertThat(saved.get("kind").asString()).isEqualTo("DAILY");
        assertThat(saved.get("time").asString()).isEqualTo("04:00");
        String nextRunAt = saved.get("nextRunAt").asString();
        assertThat(Instant.parse(nextRunAt)).isAfter(clock.instant());

        String reader = ApiClient.token("reader", Permission.MIGRATION_READ);
        JsonNode detail =
                api.call(HttpMethod.GET, "/api/migrations/" + id, null, reader).body();
        assertThat(detail.get("schedule").get("description").asString()).isEqualTo("Every day at 04:00, UTC time");
        JsonNode list = api.call(HttpMethod.GET, "/api/migrations?size=200", null, reader)
                .body();
        assertThat(summary(list, id).get("nextRunAt").asString()).isEqualTo(nextRunAt);
        JsonNode items = api.call(HttpMethod.GET, "/api/migrations/schedules", null, reader)
                .body();
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).get("migrationName").asString()).startsWith("Listed");
        assertThat(items.get(0).get("schedule").get("owner").asString()).isEqualTo("admin");

        JsonNode off = save(id, admin, Map.of("enabled", false, "kind", "DAILY", "time", "04:00"));
        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(off.get("nextRunAt").isNull()).isTrue();
        assertThat(off.get("nextRuns").size()).isZero();
        assertThat(summary(
                                api.call(HttpMethod.GET, "/api/migrations?size=200", null, reader)
                                        .body(),
                                id)
                        .get("nextRunAt")
                        .isNull())
                .isTrue();

        assertThat(api.call(HttpMethod.DELETE, path, null, ApiClient.token("runner", Permission.MIGRATION_RUN))
                        .status())
                .isEqualTo(204);
        assertThat(api.call(HttpMethod.GET, "/api/migrations/" + id, null, reader)
                        .body()
                        .get("schedule")
                        .isNull())
                .isTrue();
    }

    @Test
    void aDueScheduleStartsTheRunAsItsOwner() {
        long id = migration("Nightly");
        String olivia = ApiClient.token(
                "olivia", Permission.MIGRATION_READ, Permission.MIGRATION_RUN, Permission.CONNECTION_USE);
        JsonNode saved = save(id, olivia, Map.of("kind", "DAILY", "time", "02:30", "timeZone", "Asia/Kolkata"));
        assertThat(saved.get("owner").asString()).isEqualTo("olivia");
        Instant due = Instant.parse(saved.get("nextRunAt").asString());

        assertThat(runner.tick()).isZero();

        clock.moveTo(due.plusSeconds(5));
        int asked = FAKE.runAsRequests.size();
        assertThat(runner.tick()).isEqualTo(1);
        assertThat(FAKE.runAsRequests.subList(asked, FAKE.runAsRequests.size())).containsExactly("olivia");
        // The connection details were read with the owner's token for scheduled runs.
        JsonNode relayed = claims(FAKE.lastAuthorization);
        assertThat(relayed.get("sub").asString()).isEqualTo("olivia");
        assertThat(relayed.get("run_as").asString()).isEqualTo("schedule of migration " + id + " (" + name(id) + ")");

        JsonNode m = waitFor(id, Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS", "FAILED", "STOPPED"));
        assertThat(m.get("status").asString()).isEqualTo("FAILED");
        assertThat(m.get("startedBy").asString()).isEqualTo("olivia");
        assertThat(m.get("run").asInt()).isEqualTo(1);

        JsonNode run = endedRuns(id, 1).get(0);
        assertThat(run.get("run").asInt()).isEqualTo(1);
        assertThat(run.get("trigger").asString()).isEqualTo("SCHEDULE");
        assertThat(run.get("startedBy").asString()).isEqualTo("olivia");
        assertThat(run.get("outcome").asString()).isEqualTo("FAILED");
        assertThat(run.get("message").asString()).isNotBlank();

        JsonNode after = m.get("schedule");
        assertThat(after.get("lastResult").asString()).isEqualTo("STARTED");
        assertThat(after.get("lastMessage").asString()).isEqualTo("Run 1 started as olivia");
        assertThat(Instant.parse(after.get("nextRunAt").asString())).isEqualTo(due.plus(Duration.ofDays(1)));

        // Started by hand, the next run is recorded as such.
        Response manual = api.call(HttpMethod.POST, "/api/migrations/" + id + "/start", null, admin);
        assertThat(manual.status()).as(String.valueOf(manual.body())).isEqualTo(200);
        waitFor(id, Set.of("FAILED", "COMPLETED"));
        JsonNode both = endedRuns(id, 2);
        assertThat(both.get(0).get("trigger").asString()).isEqualTo("MANUAL");
        assertThat(both.get(0).get("run").asInt()).isEqualTo(2);
        assertThat(both.get(0).get("startedBy").asString()).isEqualTo("admin");
        assertThat(both.get(1).get("trigger").asString()).isEqualTo("SCHEDULE");
    }

    @Test
    void aRunStillGoingSkipsTheTime() {
        long id = migration("Busy");
        JsonNode saved = save(id, admin, Map.of("kind", "HOURLY", "everyHours", 2, "minute", 10));
        Instant due = Instant.parse(saved.get("nextRunAt").asString());
        migrations.transition(id, List.of(MigrationStatus.DRAFT), MigrationStatus.RUNNING);
        try {
            clock.moveTo(due.plusSeconds(1));
            int asked = FAKE.runAsRequests.size();
            assertThat(runner.tick()).isEqualTo(1);
            assertThat(FAKE.runAsRequests).hasSize(asked);

            JsonNode s = schedule(id);
            assertThat(s.get("lastResult").asString()).isEqualTo("SKIPPED");
            assertThat(s.get("lastMessage").asString())
                    .contains("was still going")
                    .contains("skipped");
            assertThat(Instant.parse(s.get("nextRunAt").asString())).isEqualTo(due.plus(Duration.ofHours(2)));
            JsonNode runs = runs(id);
            assertThat(runs.size()).isEqualTo(1);
            assertThat(runs.get(0).get("outcome").asString()).isEqualTo("SKIPPED");
            assertThat(runs.get(0).get("trigger").asString()).isEqualTo("SCHEDULE");
            assertThat(runs.get(0).get("run").isNull()).isTrue();
            assertThat(runs.get(0).get("durationMs").isNull()).isTrue();
        } finally {
            migrations.transition(id, List.of(MigrationStatus.RUNNING), MigrationStatus.STOPPED);
        }
    }

    @Test
    void aRunningDataCompareSkipsTheTime() {
        long id = migration("Compared");
        JsonNode saved = save(id, admin, Map.of("kind", "HOURLY", "everyHours", 2, "minute", 10));
        Instant due = Instant.parse(saved.get("nextRunAt").asString());
        Comparison compare = comparisons.save(Comparison.started(id, 0, false, "admin", clock.instant(), 1));
        try {
            clock.moveTo(due.plusSeconds(1));
            int asked = FAKE.runAsRequests.size();
            assertThat(runner.tick()).isEqualTo(1);
            assertThat(FAKE.runAsRequests).hasSize(asked);

            JsonNode s = schedule(id);
            assertThat(s.get("lastResult").asString()).isEqualTo("SKIPPED");
            assertThat(s.get("lastMessage").asString()).startsWith("A data compare was running at");
            assertThat(schedules.findByMigrationId(id).orElseThrow().getFailuresInRow())
                    .isZero();
            assertThat(Instant.parse(s.get("nextRunAt").asString())).isEqualTo(due.plus(Duration.ofHours(2)));
            assertThat(runs(id).get(0).get("outcome").asString()).isEqualTo("SKIPPED");
        } finally {
            comparisons.delete(compare);
        }
    }

    @Test
    void anOwnerWhoCanNoLongerRunItPausesTheSchedule() {
        long id = migration("Owner gone");
        String bob =
                ApiClient.token("bob", Permission.MIGRATION_READ, Permission.MIGRATION_RUN, Permission.CONNECTION_USE);
        Map<String, Object> hourly = Map.of("kind", "HOURLY");
        Instant due = Instant.parse(save(id, bob, hourly).get("nextRunAt").asString());
        FAKE.failRunAs("bob", 409);
        try {
            clock.moveTo(due.plusSeconds(1));
            assertThat(runner.tick()).isEqualTo(1);

            JsonNode s = schedule(id);
            assertThat(s.get("enabled").asBoolean()).isFalse();
            assertThat(s.get("nextRunAt").isNull()).isTrue();
            assertThat(s.get("lastResult").asString()).isEqualTo("NOT_STARTED");
            assertThat(s.get("pausedReason").asString())
                    .startsWith("Fake run-as failure 409 for bob. The schedule was switched off");
            JsonNode runs = runs(id);
            assertThat(runs.size()).isEqualTo(1);
            assertThat(runs.get(0).get("outcome").asString()).isEqualTo("NOT_STARTED");
            assertThat(runs.get(0).get("startedBy").asString()).isEqualTo("bob");
            assertThat(get(id).get("run").asInt()).isZero();

            clock.moveBy(Duration.ofHours(3));
            assertThat(runner.tick()).isZero();

            // Saved again by someone who can run it: switched back on, and they are the owner.
            JsonNode again = save(id, admin, hourly);
            assertThat(again.get("enabled").asBoolean()).isTrue();
            assertThat(again.get("owner").asString()).isEqualTo("admin");
            assertThat(again.get("pausedReason").isNull()).isTrue();
        } finally {
            FAKE.recoverRunAs("bob");
        }
    }

    @Test
    void whenAuthServiceDoesNotAnswerTheRunWaitsThenCountsAsNotStarted() {
        long id = migration("Waiting");
        String carol = ApiClient.token(
                "carol", Permission.MIGRATION_READ, Permission.MIGRATION_RUN, Permission.CONNECTION_USE);
        Instant due = Instant.parse(save(id, carol, Map.of("kind", "DAILY", "time", "03:00"))
                .get("nextRunAt")
                .asString());
        FAKE.failRunAs("carol", 503);
        try {
            clock.moveTo(due.plusSeconds(1));
            assertThat(runner.tick()).isEqualTo(1);
            JsonNode waiting = schedule(id);
            assertThat(waiting.get("enabled").asBoolean()).isTrue();
            assertThat(Instant.parse(waiting.get("nextRunAt").asString())).isEqualTo(due);
            assertThat(waiting.get("lastMessage").asString()).startsWith("Waiting to start: auth-service answered 503");
            assertThat(waiting.get("lastResult").isNull()).isTrue();
            assertThat(runs(id).size()).isZero();

            // It answers again: the same due time starts at the next check.
            FAKE.recoverRunAs("carol");
            clock.moveBy(Duration.ofSeconds(15));
            assertThat(runner.tick()).isEqualTo(1);
            JsonNode started = schedule(id);
            assertThat(started.get("lastResult").asString()).isEqualTo("STARTED");
            assertThat(Instant.parse(started.get("nextRunAt").asString())).isEqualTo(due.plus(Duration.ofDays(1)));
            waitFor(id, Set.of("FAILED", "COMPLETED"));
            assertThat(endedRuns(id, 1).get(0).get("trigger").asString()).isEqualTo("SCHEDULE");

            // Down for longer than schedule-retry (10 minutes): that time did not start.
            FAKE.failRunAs("carol", 503);
            Instant nextDue = due.plus(Duration.ofDays(1));
            clock.moveTo(nextDue.plusSeconds(1));
            assertThat(runner.tick()).isEqualTo(1);
            clock.moveBy(Duration.ofMinutes(11));
            assertThat(runner.tick()).isEqualTo(1);
            JsonNode gaveUp = schedule(id);
            assertThat(gaveUp.get("enabled").asBoolean()).isTrue();
            assertThat(gaveUp.get("lastResult").asString()).isEqualTo("NOT_STARTED");
            assertThat(gaveUp.get("lastMessage").asString()).contains("waited 10 minutes");
            assertThat(Instant.parse(gaveUp.get("nextRunAt").asString())).isEqualTo(nextDue.plus(Duration.ofDays(1)));
            assertThat(runs(id).get(0).get("outcome").asString()).isEqualTo("NOT_STARTED");
        } finally {
            FAKE.recoverRunAs("carol");
        }
    }

    @Test
    void threeRunsInARowThatCannotStartPauseTheSchedule() {
        // Its connection was deleted: every start is refused.
        long id = migration("Lost connection", "deleted-connection");
        Instant due = Instant.parse(
                save(id, admin, Map.of("kind", "HOURLY")).get("nextRunAt").asString());
        for (int i = 0; i < 3; i++) {
            clock.moveTo(due.plus(Duration.ofHours(i)).plusSeconds(1));
            assertThat(runner.tick()).isEqualTo(1);
        }
        JsonNode s = schedule(id);
        assertThat(s.get("enabled").asBoolean()).isFalse();
        assertThat(s.get("pausedReason").asString())
                .contains("deleted-connection used by this migration no longer exists")
                .contains("(3 times in a row)");
        JsonNode runs = runs(id);
        assertThat(runs.size()).isEqualTo(3);
        runs.forEach(r -> assertThat(r.get("outcome").asString()).isEqualTo("NOT_STARTED"));
    }

    @Test
    void deletingTheMigrationDeletesItsScheduleAndHistory() {
        long id = migration("Short lived");
        save(id, admin, Map.of("kind", "HOURLY"));
        assertThat(api.call(HttpMethod.DELETE, "/api/migrations/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(schedules.findByMigrationId(id)).isEmpty();
        assertThat(api.call(HttpMethod.GET, "/api/migrations/schedules", null, admin)
                        .body()
                        .size())
                .isZero();
        assertThat(api.call(HttpMethod.GET, "/api/migrations/" + id + "/runs", null, admin)
                        .status())
                .isEqualTo(404);
    }

    @Test
    void tokensForScheduledRunsDoNotWorkOnTheApi() {
        String runAs = ApiClient.runAsToken("olivia", List.of("MIGRATION_READ"), "schedule of migration 1");
        Response r = api.call(HttpMethod.GET, "/api/migrations", null, runAs);
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.detail()).isEqualTo("This token is only for DataMine's own services");
    }

    // ------------------------------------------------------------------ helpers

    private long migration(String name) {
        return migration(name, "down");
    }

    /** A migration of one table, saved as it would be created (creating one through the API needs a database). */
    private long migration(String name, String connectionId) {
        Migration m = new Migration(
                name + " " + UUID.randomUUID().toString().substring(0, 6),
                null,
                connectionId,
                "Down PG",
                DatabaseType.POSTGRESQL,
                "public",
                connectionId,
                "Down PG",
                DatabaseType.POSTGRESQL,
                "copy",
                new MigrationOptionsDto(null, null, null, null, null, null, null, null, null, null, null, null)
                        .toOptions(),
                "admin",
                Instant.now());
        m.addTable(new TableTask("orders", "orders", null, null, null, null, false, null));
        return migrations.saveAndFlush(m).getId();
    }

    private JsonNode save(long id, String token, Map<String, Object> body) {
        Response r = api.call(HttpMethod.PUT, "/api/migrations/" + id + "/schedule", body, token);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        return r.body();
    }

    private JsonNode get(long id) {
        return api.call(HttpMethod.GET, "/api/migrations/" + id, null, admin).body();
    }

    private String name(long id) {
        return get(id).get("name").asString();
    }

    private JsonNode schedule(long id) {
        return get(id).get("schedule");
    }

    private JsonNode runs(long id) {
        Response r = api.call(HttpMethod.GET, "/api/migrations/" + id + "/runs", null, admin);
        assertThat(r.status()).isEqualTo(200);
        return r.body().get("content");
    }

    /** The run history, newest first, once {@code count} runs are there and none is still going. */
    private JsonNode endedRuns(long id, int count) {
        long deadline = System.currentTimeMillis() + 60_000;
        JsonNode runs = runs(id);
        while (System.currentTimeMillis() < deadline
                && (runs.size() < count
                        || "RUNNING".equals(runs.get(0).get("outcome").asString()))) {
            pause();
            runs = runs(id);
        }
        assertThat(runs.size()).isEqualTo(count);
        return runs;
    }

    private JsonNode waitFor(long id, Set<String> statuses) {
        long deadline = System.currentTimeMillis() + 60_000;
        JsonNode m = get(id);
        while (!statuses.contains(m.get("status").asString()) && System.currentTimeMillis() < deadline) {
            pause();
            m = get(id);
        }
        assertThat(m.get("status").asString()).isIn(statuses);
        return m;
    }

    private static JsonNode summary(JsonNode page, long id) {
        for (JsonNode m : page.get("content")) {
            if (m.get("id").asLong() == id) return m;
        }
        throw new AssertionError("Migration " + id + " is not listed: " + page);
    }

    private static JsonNode claims(String authorization) {
        String token = authorization.substring("Bearer ".length());
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8);
        return JsonMapper.builder().build().readTree(payload);
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
