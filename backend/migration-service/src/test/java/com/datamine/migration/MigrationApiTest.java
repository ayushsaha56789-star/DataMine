package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.migration.ApiClient.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The migration-service API over real HTTP with the real security chain and Spring Batch on an in-memory
 * database. connection-service and schema-service are replaced by a fake; no user database is needed.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.connect-timeout=3s"
        })
class MigrationApiTest {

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

    ApiClient api;
    String admin;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    @Test
    void aSignInThatMustChooseANewPasswordCannotUseTheApi() {
        String token = ApiClient.mustChangePasswordToken("nina", Permission.MIGRATION_READ, Permission.MIGRATION_RUN);
        for (HttpMethod method : new HttpMethod[] {HttpMethod.GET, HttpMethod.POST}) {
            Response r = api.call(method, "/api/migrations", method == HttpMethod.POST ? Map.of() : null, token);
            assertThat(r.status()).as(method.name()).isEqualTo(403);
            assertThat(r.detail())
                    .isEqualTo("Choose a new password first: until then, your sign-in works only for changing the"
                            + " password.");
        }
        assertThat(api.call(HttpMethod.GET, "/api/migrations", null, ApiClient.token("nina", Permission.MIGRATION_READ))
                        .status())
                .isEqualTo(200);
    }

    @Test
    void theTransformCatalogueDescribesEveryTransform() {
        Response r = api.call(HttpMethod.GET, "/api/migrations/transforms", null, admin);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().size()).isEqualTo(23);
        JsonNode mask = null;
        for (JsonNode t : r.body()) if (t.get("type").asString().equals("MASK")) mask = t;
        assertThat(mask.get("category").asString()).isEqualTo("Privacy");
        assertThat(mask.get("params").toString()).contains("keepLast").contains("maskChar");
        JsonNode toBoolean = null;
        for (JsonNode t : r.body()) if (t.get("type").asString().equals("TO_BOOLEAN")) toBoolean = t;
        assertThat(toBoolean.get("outputType").asString()).isEqualTo("BOOLEAN");
    }

    @Test
    void requestsAreValidatedBeforeAnyDatabaseIsTouched() {
        Response empty = api.call(HttpMethod.POST, "/api/migrations", Map.of(), admin);
        assertThat(empty.status()).isEqualTo(400);
        assertThat(empty.error("name")).isEqualTo("Give the migration a name");
        assertThat(empty.error("sourceConnectionId")).isEqualTo("Choose the source connection");

        Map<String, Object> body = request("down");
        body.put("options", Map.of("chunkSize", 5, "parallelism", 99, "maxErrorRows", -1));
        Response bounds = api.call(HttpMethod.POST, "/api/migrations", body, admin);
        assertThat(bounds.status()).isEqualTo(400);
        assertThat(bounds.error("options.chunkSize")).isEqualTo("Use 10 to 50000");
        assertThat(bounds.error("options.parallelism")).isEqualTo("Use 1 to 16");
        assertThat(bounds.error("options.maxErrorRows")).isEqualTo("Use 0 to 1000000");

        Map<String, Object> blankTable = request("down");
        blankTable.put("tables", List.of(Map.of("sourceTable", " ")));
        assertThat(api.call(HttpMethod.POST, "/api/migrations", blankTable, admin)
                        .error("tables[0].sourceTable"))
                .isEqualTo("Choose a source table");

        // valid shape, but the source database is down
        Response down = api.call(HttpMethod.POST, "/api/migrations", request("down"), admin);
        assertThat(down.status()).isEqualTo(502);
        assertThat(down.detail()).startsWith("Could not work with Down PG");
        assertThat(FAKE.lastAuthorization).isEqualTo("Bearer " + admin);
    }

    @Test
    void permissionsAreEnforced() {
        String reader = ApiClient.token("reader", Permission.MIGRATION_READ);
        String runnerWithoutUse = ApiClient.token("runner", Permission.MIGRATION_READ, Permission.MIGRATION_RUN);
        assertThat(api.call(HttpMethod.GET, "/api/migrations", null, reader).status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.POST, "/api/migrations", request("down"), reader)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/migrations", request("down"), runnerWithoutUse)
                        .status())
                .as("creating also needs CONNECTION_USE")
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/1/stop", null, reader)
                        .status())
                .isEqualTo(403);
        Map<String, Object> preview =
                Map.of("sourceConnectionId", "down", "sourceSchema", "public", "table", Map.of("sourceTable", "t"));
        assertThat(api.call(HttpMethod.POST, "/api/migrations/preview", preview, runnerWithoutUse)
                        .status())
                .as("preview also needs CONNECTION_USE")
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/migrations", null, ApiClient.token("x", Permission.SCHEMA_READ))
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/migrations/stats", null, null).status())
                .isEqualTo(401);
        // a data compare opens both connections; stopping one only needs MIGRATION_RUN
        assertThat(api.call(HttpMethod.POST, "/api/migrations/1/compare", null, reader)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/1/compare", null, runnerWithoutUse)
                        .status())
                .as("comparing also needs CONNECTION_USE")
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/1/comparisons/1/stop", null, reader)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/migrations/1/comparisons", null, null)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void emptyListsStatsAndMissingMigrations() {
        Response list = api.call(HttpMethod.GET, "/api/migrations?status=running&size=5", null, admin);
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body().get("totalElements").asLong()).isZero();
        assertThat(api.call(HttpMethod.GET, "/api/migrations?status=bogus", null, admin)
                        .status())
                .isEqualTo(400);

        JsonNode stats =
                api.call(HttpMethod.GET, "/api/migrations/stats", null, admin).body();
        assertThat(stats.get("rowsPerDay").size()).isEqualTo(14);
        assertThat(stats.get("successRate").asDouble()).isZero();

        for (String path : List.of(
                "/api/migrations/999",
                "/api/migrations/999/logs",
                "/api/migrations/999/comparisons",
                "/api/migrations/999/comparisons/1")) {
            assertThat(api.call(HttpMethod.GET, path, null, admin).status())
                    .as(path)
                    .isEqualTo(404);
        }
        assertThat(api.call(HttpMethod.POST, "/api/migrations/999/start", null, admin)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/999/compare", null, admin)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/999/comparisons/1/stop", null, admin)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.DELETE, "/api/migrations/999", null, admin)
                        .status())
                .isEqualTo(404);
    }

    static Map<String, Object> request(String connectionId) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Test migration");
        body.put("sourceConnectionId", connectionId);
        body.put("sourceSchema", "public");
        body.put("targetConnectionId", connectionId);
        body.put("targetSchema", "copy");
        body.put("tables", List.of());
        return body;
    }
}
