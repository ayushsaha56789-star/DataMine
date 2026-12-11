package com.datamine.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.schema.ApiClient.Response;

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
 * The schema-service API over real HTTP with the real security chain. connection-service is replaced by a small
 * fake; no real database is needed (connections point at a closed port).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:schema-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.schema.connect-timeout=3s"
        })
class SchemaApiTest {

    static final FakeConnectionService CONNECTIONS = FakeConnectionService.start();

    static {
        CONNECTIONS.put("down", "Down PG", "POSTGRESQL", "127.0.0.1", 1, "app", "u", "p");
        CONNECTIONS.fail("forbidden", 403);
        CONNECTIONS.fail("broken-key", 409);
    }

    @DynamicPropertySource
    static void connectionService(DynamicPropertyRegistry registry) {
        registry.add("datamine.connections.service-url", CONNECTIONS::url);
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
    void dialectsListTheFourEngines() {
        Response r = api.call(HttpMethod.GET, "/api/schema/dialects", null, ApiClient.token("anyone"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().size()).isEqualTo(4);
        JsonNode pg = r.body().get(2);
        assertThat(pg.get("type").asString()).isEqualTo("POSTGRESQL");
        assertThat(pg.get("identifierCase").asString()).isEqualTo("LOWER");
        assertThat(pg.get("maxIdentifierLength").asInt()).isEqualTo(63);
    }

    @Test
    void theTypeMatrixFollowsCustomRules() {
        Response before =
                api.call(HttpMethod.GET, "/api/schema/type-mappings?source=oracle&target=postgres", null, admin);
        assertThat(before.status()).isEqualTo(200);
        JsonNode money = row(before.body(), "NUMBER(12,2)");
        assertThat(money.get("canonical").asString()).isEqualTo("DECIMAL(12,2)");
        assertThat(money.get("ruleApplied").asBoolean()).isFalse();

        Response created = api.call(
                HttpMethod.POST,
                "/api/schema/mapping-rules",
                rule("ORACLE", " number ", "POSTGRESQL", "NUMERIC({precision},{scale})"),
                admin);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("sourceTypeName").asString()).isEqualTo("NUMBER");
        assertThat(created.body().get("createdBy").asString()).isEqualTo("admin");
        long id = created.body().get("id").asLong();

        JsonNode after = row(
                api.call(HttpMethod.GET, "/api/schema/type-mappings?source=ORACLE&target=POSTGRESQL", null, admin)
                        .body(),
                "NUMBER(12,2)");
        assertThat(after.get("targetType").asString()).isEqualTo("NUMERIC(12,2)");
        assertThat(after.get("ruleApplied").asBoolean()).isTrue();
        // the rule names PostgreSQL, so Db2 is untouched
        JsonNode db2 = row(
                api.call(HttpMethod.GET, "/api/schema/type-mappings?source=ORACLE&target=DB2", null, admin)
                        .body(),
                "NUMBER(12,2)");
        assertThat(db2.get("ruleApplied").asBoolean()).isFalse();

        Response duplicate = api.call(
                HttpMethod.POST, "/api/schema/mapping-rules", rule("ORACLE", "NUMBER", "POSTGRESQL", "DECIMAL"), admin);
        assertThat(duplicate.status()).isEqualTo(409);

        assertThat(api.call(HttpMethod.DELETE, "/api/schema/mapping-rules/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(api.call(HttpMethod.DELETE, "/api/schema/mapping-rules/" + id, null, admin)
                        .status())
                .isEqualTo(404);

        Response bad = api.call(HttpMethod.GET, "/api/schema/type-mappings?source=mysql", null, admin);
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.error("source")).contains("mysql");
        assertThat(bad.error("target")).isNotNull();
    }

    @Test
    void ruleDefinitionsCannotCarrySql() {
        for (String unsafe : new String[] {
            "VARCHAR(10); DROP TABLE x", "TEXT -- comment", "VARCHAR('a')", "NUMERIC({digits})", "NUMERIC(10", "TEXT}"
        }) {
            Response r =
                    api.call(HttpMethod.POST, "/api/schema/mapping-rules", rule(null, "TEXT", null, unsafe), admin);
            assertThat(r.status()).as(unsafe).isEqualTo(400);
            assertThat(r.error("targetDefinition")).as(unsafe).isNotBlank();
        }
        Response badType = api.call(
                HttpMethod.POST, "/api/schema/mapping-rules", rule(null, "NUMBER(10)", null, "INTEGER"), admin);
        assertThat(badType.error("sourceTypeName")).contains("type name only");
        Response blank = api.call(HttpMethod.POST, "/api/schema/mapping-rules", rule(null, " ", null, " "), admin);
        assertThat(blank.error("sourceTypeName")).isNotNull();
        assertThat(blank.error("targetDefinition")).isNotNull();
    }

    @Test
    void permissionsAreEnforced() {
        String reader = ApiClient.token("reader", Permission.SCHEMA_READ);
        String readerWithUse = ApiClient.token("planner", Permission.SCHEMA_READ, Permission.CONNECTION_USE);
        assertThat(api.call(HttpMethod.GET, "/api/schema/mapping-rules", null, reader)
                        .status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.POST, "/api/schema/mapping-rules", rule(null, "TEXT", null, "CLOB"), reader)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/schema/plan", sync("down", "down"), reader)
                        .status())
                .as("planning also needs CONNECTION_USE")
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/schema/apply", sync("down", "down"), readerWithUse)
                        .status())
                .as("applying needs SCHEMA_SYNC")
                .isEqualTo(403);
        assertThat(api.call(
                                HttpMethod.GET,
                                "/api/schema/history",
                                null,
                                ApiClient.token("x", Permission.CONNECTION_USE))
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/schema/type-mappings?source=ORACLE&target=DB2", null, null)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void planRequestsAreValidated() {
        Response r = api.call(HttpMethod.POST, "/api/schema/plan", Map.of("tables", List.of()), admin);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.error("sourceConnectionId")).isEqualTo("Choose the source connection");
        assertThat(r.error("targetSchema")).isEqualTo("Choose the target schema");
    }

    @Test
    void connectionProblemsAreExplained() {
        Response missing = api.call(HttpMethod.POST, "/api/schema/plan", sync("nope", "down"), admin);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.detail()).isEqualTo("Connection nope was not found");

        Response forbidden = api.call(HttpMethod.POST, "/api/schema/plan", sync("forbidden", "down"), admin);
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.detail()).contains("permission to use connection forbidden");

        Response key = api.call(HttpMethod.POST, "/api/schema/plan", sync("broken-key", "down"), admin);
        assertThat(key.status()).isEqualTo(409);
        assertThat(key.detail()).isEqualTo("Fake failure 409 for broken-key");

        // the database itself is down: the user's token and the internal key reached connection-service
        Response down = api.call(HttpMethod.POST, "/api/schema/plan", sync("down", "down"), admin);
        assertThat(down.status()).isEqualTo(502);
        assertThat(down.detail()).startsWith("Could not work with Down PG:");
        assertThat(CONNECTIONS.lastInternalKey).isEqualTo(ApiClient.INTERNAL_KEY);
        assertThat(CONNECTIONS.lastAuthorization).isEqualTo("Bearer " + admin);
    }

    @Test
    void theMigrationServiceReadsRulesWithTheInternalKeyOnly() {
        Response created = api.call(
                HttpMethod.POST, "/api/schema/mapping-rules", rule("DB2", "GRAPHIC", null, "NCHAR({length})"), admin);
        long id = created.body().get("id").asLong();
        assertThat(api.call(HttpMethod.GET, "/internal/mapping-rules", null, null)
                        .status())
                .isEqualTo(403);
        Response rules = api.call(
                HttpMethod.GET,
                "/internal/mapping-rules",
                null,
                null,
                Map.of("X-Internal-Key", ApiClient.INTERNAL_KEY));
        assertThat(rules.status()).isEqualTo(200);
        assertThat(rules.body().toString())
                .contains("\"sourceTypeName\":\"GRAPHIC\"")
                .contains("NCHAR({length})");
        api.call(HttpMethod.DELETE, "/api/schema/mapping-rules/" + id, null, admin);
    }

    @Test
    void historyStartsEmptyAndUnknownRunsAre404() {
        Response page = api.call(HttpMethod.GET, "/api/schema/history?size=5", null, admin);
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.body().get("size").asInt()).isEqualTo(5);
        assertThat(api.call(HttpMethod.GET, "/api/schema/history/999999", null, admin)
                        .status())
                .isEqualTo(404);
    }

    // ------------------------------------------------------------------ helpers

    private static JsonNode row(JsonNode rows, String sourceType) {
        for (JsonNode r : rows) if (r.get("sourceType").asString().equals(sourceType)) return r;
        throw new AssertionError("no row for " + sourceType);
    }

    private static Map<String, Object> rule(String source, String type, String target, String definition) {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceDb", source);
        body.put("sourceTypeName", type);
        body.put("targetDb", target);
        body.put("targetDefinition", definition);
        body.put("description", "test");
        return body;
    }

    static Map<String, Object> sync(String sourceId, String targetId) {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceConnectionId", sourceId);
        body.put("sourceSchema", "public");
        body.put("targetConnectionId", targetId);
        body.put("targetSchema", "copy");
        body.put("tables", List.of());
        return body;
    }
}
