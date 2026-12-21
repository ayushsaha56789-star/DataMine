package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.observability.DbCalls;
import com.datamine.dialect.DatabaseType;
import com.datamine.migration.ApiClient.Response;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.repository.MigrationRepository;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Observability on a real service: the metrics for Prometheus only with the metrics token, the trace id in error
 * answers and their header, a trace continued from the caller (the gateway sends {@code traceparent}), and a failed
 * run that keeps the trace of the click that started it, is counted, and whose database calls are spans of that same
 * trace, from the request through the job's thread to the connection that failed.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:observability-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.connect-timeout=3s",
            "datamine.migration.schedule-poll=0",
            "datamine.notify.webhook-poll=0",
            "datamine.metrics.token=" + ObservabilityApiTest.METRICS_TOKEN
        })
class ObservabilityApiTest {

    static final String METRICS_TOKEN = "test-only-metrics-token-0123456789";
    static final FakeServices FAKE = FakeServices.start();
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");

    static {
        FAKE.put("down", "Down PG", "POSTGRESQL", "127.0.0.1", 1, "app", "u", "p");
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("datamine.connections.service-url", FAKE::url);
        registry.add("datamine.migration.schema-service-url", FAKE::url);
    }

    /** The database calls' observations, as they end. */
    @TestConfiguration
    static class Calls {
        static final List<Observation.Context> DB = new CopyOnWriteArrayList<>();

        @Bean
        ObservationHandler<Observation.Context> databaseCalls() {
            return new ObservationHandler<>() {
                @Override
                public boolean supportsContext(Observation.Context context) {
                    return DbCalls.NAME.equals(context.getName());
                }

                @Override
                public void onStop(Observation.Context context) {
                    DB.add(context);
                }
            };
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    MigrationRepository migrations;

    ApiClient api;
    String admin;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    @Test
    void theMetricsNeedTheMetricsToken() throws Exception {
        HttpResponse<String> none = metrics(null);
        assertThat(none.statusCode()).isEqualTo(401);
        assertThat(none.headers().firstValue("WWW-Authenticate")).hasValue("Bearer realm=\"metrics\"");
        assertThat(none.body()).contains("DATAMINE_METRICS_TOKEN");
        // a sign-in token is not the metrics token, not even an administrator's
        assertThat(metrics("Bearer " + admin).statusCode()).isEqualTo(401);
        assertThat(metrics("Bearer " + METRICS_TOKEN + "x").statusCode()).isEqualTo(401);
        assertThat(metrics("Basic " + METRICS_TOKEN).statusCode()).isEqualTo(401);

        HttpResponse<String> scrape = metrics("Bearer " + METRICS_TOKEN);
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body())
                .contains("datamine_migrations{")
                .contains("status=\"failed\"")
                .contains("application=\"migration-service\"")
                .contains("jvm_memory_used_bytes")
                .contains("http_server_requests_seconds")
                // the ended runs are there before any run, at 0: Prometheus sees the first one as an increase
                .containsPattern(
                        "datamine_migration_runs_total\\{[^}]*outcome=\"failed\"[^}]*trigger=\"schedule\"[^}]*} 0\\.0");
    }

    @Test
    void answersCarryTheTraceIdAndContinueTheCallersTrace() {
        Response missing = api.call(HttpMethod.GET, "/api/migrations/987654", null, admin);
        assertThat(missing.status()).isEqualTo(404);
        String trace = missing.body().get("traceId").asString();
        assertThat(trace).matches(TRACE_ID);
        assertThat(missing.headers().getFirst("X-Trace-Id")).isEqualTo(trace);

        // refused before any controller: the security filters' answers have it too
        Response refused = api.call(HttpMethod.GET, "/api/migrations", null, null);
        assertThat(refused.status()).isEqualTo(401);
        assertThat(refused.body().get("traceId").asString()).matches(TRACE_ID);

        // the gateway passes its trace on: the service continues it
        String given = newTraceId();
        Response continued = api.call(HttpMethod.GET, "/api/migrations/987654", null, admin, traceparent(given));
        assertThat(continued.body().get("traceId").asString()).isEqualTo(given);
        assertThat(continued.headers().getFirst("X-Trace-Id")).isEqualTo(given);
        Response ok = api.call(HttpMethod.GET, "/api/migrations", null, admin, traceparent(given));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.headers().getFirst("X-Trace-Id")).isEqualTo(given);
    }

    @Test
    void aFailedRunKeepsTheTraceOfItsClickAndIsCounted() throws Exception {
        double failedBefore = runs("failed");
        long id = migration("Traced");
        String click = newTraceId();
        Response start = api.call(HttpMethod.POST, "/api/migrations/" + id + "/start", null, admin, traceparent(click));
        assertThat(start.status()).isBetween(200, 299);
        await(id, "FAILED");

        // the run history shows the click's trace id: the reference to look the run up by
        JsonNode runs = api.call(HttpMethod.GET, "/api/migrations/" + id + "/runs", null, admin)
                .body();
        JsonNode run = runs.isArray() ? runs.get(0) : runs.get("content").get(0);
        assertThat(run.get("outcome").asString()).isEqualTo("FAILED");
        assertThat(run.get("traceId").asString()).isEqualTo(click);

        // counted for the alert on failed runs
        assertThat(runs("failed")).isEqualTo(failedBefore + 1);
        assertThat(metrics("Bearer " + METRICS_TOKEN).body())
                .containsPattern(
                        "datamine_db_seconds_count\\{[^}]*db_operation=\"CONNECT\"[^}]*db_system=\"postgresql\"");

        // the database call that failed: connecting, in the job's thread, inside the trace of the click
        Observation.Context connect = Calls.DB.stream()
                .filter(c -> "connect postgresql".equals(c.getContextualName()) && c.getError() != null)
                .findFirst()
                .orElseThrow();
        Observation.ContextView root = connect;
        while (root.getParentObservation() != null) {
            root = root.getParentObservation().getContextView();
        }
        assertThat(root).isInstanceOf(ServerRequestObservationContext.class);
        // its route: the request itself is recycled once answered
        assertThat(((ServerRequestObservationContext) root).getPathPattern()).isEqualTo("/api/migrations/{id}/start");
    }

    private HttpResponse<String> metrics(String authorization) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus"));
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The count of ended runs with this outcome, from the metrics. */
    private double runs(String outcome) throws Exception {
        Matcher m = Pattern.compile(
                        "datamine_migration_runs_total\\{[^}]*outcome=\"" + outcome + "\"[^}]*} ([0-9.eE+-]+)")
                .matcher(metrics("Bearer " + METRICS_TOKEN).body());
        double total = 0;
        while (m.find()) total += Double.parseDouble(m.group(1));
        return total;
    }

    private static String newTraceId() {
        byte[] bytes = new byte[16];
        ThreadLocalRandom.current().nextBytes(bytes);
        bytes[0] |= 1;
        return HexFormat.of().formatHex(bytes);
    }

    private static Map<String, String> traceparent(String traceId) {
        byte[] span = new byte[8];
        ThreadLocalRandom.current().nextBytes(span);
        span[0] |= 1;
        return Map.of("traceparent", "00-" + traceId + "-" + HexFormat.of().formatHex(span) + "-01");
    }

    private void await(long id, String status) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Duration.ofSeconds(30).toMillis();
        String now = null;
        while (System.currentTimeMillis() < deadline) {
            now = api.call(HttpMethod.GET, "/api/migrations/" + id, null, admin)
                    .body()
                    .get("status")
                    .asString();
            if (status.equals(now)) return;
            Thread.sleep(200);
        }
        assertThat(now).isEqualTo(status);
    }

    /** A migration of one table from a database that does not answer (runs fail within seconds). */
    private long migration(String name) {
        Migration m = new Migration(
                name + " " + UUID.randomUUID().toString().substring(0, 6),
                null,
                "down",
                "Down PG",
                DatabaseType.POSTGRESQL,
                "public",
                "down",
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
}
