package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.connection.ApiClient.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The SQL workspace API without a real database: permissions, the read-only check, history and saved queries.
 * Queries that pass the check reach a closed local port. {@code PostgresQueryTest} runs queries for real.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:queries-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.connection.test-timeout=3s",
            "datamine.connection.sql.history-kept=3",
            "datamine.connection.sql.max-length=2000",
            "datamine.connection.sql.saved-per-user=3"
        })
class QueryApiTest {

    /** Nothing listens here, so connecting fails at once with "connection refused". */
    private static final int CLOSED_PORT = 1;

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
    void queriesNeedRunQueriesAndUseConnections() {
        String id = connection();
        Map<String, Object> query = Map.of("sql", "select 1");
        String browser = ApiClient.token("cora", Permission.CONNECTION_READ, Permission.CONNECTION_USE);
        assertThat(api.call(HttpMethod.POST, queryPath(id), query, browser).status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/queries/history", null, browser)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/queries/saved", null, browser).status())
                .isEqualTo(403);

        String noConnections = ApiClient.token("quinn", Permission.QUERY_RUN);
        assertThat(api.call(HttpMethod.POST, queryPath(id), query, noConnections)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/queries/history", null, noConnections)
                        .status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.POST, queryPath(id), query, null).status())
                .isEqualTo(401);
    }

    @Test
    void statementsThatMayChangeSomethingAreRefusedAndRemembered() {
        String id = connection();
        String rita = user("rita");
        Response delete = run(id, "delete from orders", rita);
        assertThat(delete.status()).isEqualTo(400);
        assertThat(delete.detail())
                .startsWith("Only queries that read can run here")
                .contains("(not DELETE)");
        assertThat(run(id, "select 1; drop table orders", rita).detail()).contains("one statement at a time");

        Response down = run(id, "select 1", rita);
        assertThat(down.status()).isEqualTo(502);
        assertThat(down.detail()).startsWith("Could not connect to Query test");

        JsonNode history = history(rita);
        assertThat(history.size()).isEqualTo(3);
        assertThat(history.get(0).get("outcome").asString()).isEqualTo("FAILED");
        assertThat(history.get(0).get("connectionName").asString()).startsWith("Query test");
        assertThat(history.get(1).get("outcome").asString()).isEqualTo("REFUSED");
        assertThat(history.get(1).get("sql").asString()).isEqualTo("select 1; drop table orders");
        assertThat(history.get(2).get("message").asString()).contains("(not DELETE)");

        assertThat(api.call(HttpMethod.POST, queryPath(id), Map.of("sql", " "), rita)
                        .error("sql"))
                .isEqualTo("Type a query to run");
        assertThat(api.call(HttpMethod.POST, queryPath(id), Map.of("sql", "select 1", "runId", "x"), rita)
                        .error("runId"))
                .contains("8 to 64");
        assertThat(run(id, "select '" + "x".repeat(2000) + "'", rita).error("sql"))
                .isEqualTo("A query can have at most 2000 characters");
        assertThat(run("no-such-connection", "select 1", rita).status()).isEqualTo(404);
        assertThat(api.call(HttpMethod.POST, "/api/queries/running/abcdefgh-1/stop", null, rita)
                        .status())
                .isEqualTo(404);
    }

    @Test
    void historyKeepsTheNewestQueriesOfEachPerson() {
        String id = connection();
        String sam = user("sam");
        String tom = user("tom");
        for (int i = 1; i <= 5; i++) run(id, "update t set n = " + i, sam);
        run(id, "drop table x", tom);

        JsonNode mine = history(sam);
        assertThat(mine.size()).as("datamine.connection.sql.history-kept=3").isEqualTo(3);
        assertThat(mine.get(0).get("sql").asString()).isEqualTo("update t set n = 5");
        assertThat(mine.get(2).get("sql").asString()).isEqualTo("update t set n = 3");
        assertThat(api.call(HttpMethod.GET, "/api/queries/history?limit=1", null, sam)
                        .body()
                        .size())
                .isEqualTo(1);
        assertThat(history(tom).size()).isEqualTo(1);

        assertThat(api.call(HttpMethod.DELETE, "/api/queries/history", null, sam)
                        .status())
                .isEqualTo(204);
        assertThat(history(sam).size()).isZero();
        assertThat(history(tom).size()).isEqualTo(1);
    }

    @Test
    void savedQueriesArePrivateUnlessSharedAndOnlyTheirOwnerChangesThem() {
        String id = connection();
        String ann = user("ann");
        String ben = user("ben");

        Response created = save(saved("Top customers", "select * from customers", id, true), ann);
        assertThat(created.status()).isEqualTo(201);
        long shared = created.body().get("id").asLong();
        assertThat(created.body().get("connectionName").asString()).startsWith("Query test");
        assertThat(created.body().get("mine").asBoolean()).isTrue();
        long drafts = save(saved("Drafts", "select 2", null, false), ann)
                .body()
                .get("id")
                .asLong();

        // names are unique per person, whatever their case; others may use the same name
        assertThat(save(saved("TOP CUSTOMERS", "select 3", null, false), ann).error("name"))
                .isEqualTo("You already have a saved query named TOP CUSTOMERS");
        assertThat(save(saved("Top customers", "select 4", null, false), ben).status())
                .isEqualTo(201);
        assertThat(save(saved("Bad", "select 5", "no-such-connection", false), ben)
                        .error("connectionId"))
                .isEqualTo("This connection does not exist");

        JsonNode bens = list(ben);
        assertThat(texts(bens, "name")).containsExactly("Top customers", "Top customers");
        assertThat(texts(bens, "owner")).containsExactly("ann", "ben");
        assertThat(bens.get(0).get("mine").asBoolean()).isFalse();

        // others read a shared query but cannot change it; a private one does not exist for them
        assertThat(api.call(
                                HttpMethod.PUT,
                                "/api/queries/saved/" + shared,
                                saved("Mine now", "select 6", null, false),
                                ben)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.DELETE, "/api/queries/saved/" + shared, null, ben)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.DELETE, "/api/queries/saved/" + drafts, null, ben)
                        .status())
                .isEqualTo(404);

        Response renamed = api.call(
                HttpMethod.PUT,
                "/api/queries/saved/" + shared,
                saved("Best customers", "select * from customers order by spend desc", id, false),
                ann);
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.body().get("shared").asBoolean()).isFalse();
        assertThat(texts(list(ben), "name")).containsExactly("Top customers");
        assertThat(texts(list(ann), "name")).containsExactly("Best customers", "Drafts");

        assertThat(save(saved("Third", "select 7", null, false), ann).status()).isEqualTo(201);
        Response full = save(saved("Fourth", "select 8", null, false), ann);
        assertThat(full.status()).as("datamine.connection.sql.saved-per-user=3").isEqualTo(409);
        assertThat(full.detail()).startsWith("You have 3 saved queries");

        assertThat(api.call(HttpMethod.DELETE, "/api/queries/saved/" + drafts, null, ann)
                        .status())
                .isEqualTo(204);
        assertThat(texts(list(ann), "name")).containsExactly("Best customers", "Third");
    }

    // ------------------------------------------------------------------ helpers

    private String connection() {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Query test " + UUID.randomUUID().toString().substring(0, 8));
        body.put("type", "POSTGRESQL");
        body.put("host", "localhost");
        body.put("port", CLOSED_PORT);
        body.put("database", "app");
        body.put("username", "tester");
        body.put("password", "secret-pw");
        body.put("environment", "DEV");
        body.put("properties", Map.of());
        body.put("tags", new ArrayList<>());
        Response r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body().get("id").asString();
    }

    private static String user(String name) {
        return ApiClient.token(name, Permission.QUERY_RUN, Permission.CONNECTION_USE, Permission.CONNECTION_READ);
    }

    private static String queryPath(String id) {
        return "/api/connections/" + id + "/query";
    }

    private Response run(String id, String sql, String token) {
        return api.call(HttpMethod.POST, queryPath(id), Map.of("sql", sql), token);
    }

    private JsonNode history(String token) {
        return api.call(HttpMethod.GET, "/api/queries/history", null, token).body();
    }

    private Response save(Map<String, Object> body, String token) {
        return api.call(HttpMethod.POST, "/api/queries/saved", body, token);
    }

    private JsonNode list(String token) {
        return api.call(HttpMethod.GET, "/api/queries/saved", null, token).body();
    }

    private static Map<String, Object> saved(String name, String sql, String connectionId, boolean shared) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("sql", sql);
        body.put("connectionId", connectionId);
        body.put("schema", connectionId == null ? null : "public");
        body.put("shared", shared);
        return body;
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get(field).asString()));
        return out;
    }
}
