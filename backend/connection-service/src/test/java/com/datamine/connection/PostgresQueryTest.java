package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.connection.ApiClient.Response;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.ConnectionTester;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The SQL workspace against a real PostgreSQL: results, limits, the read-only transaction, the time limit and
 * stopping. Runs only when DATAMINE_IT_PG_HOST is set (with DATAMINE_IT_PG_PORT, _DB, _USER, _PASSWORD).
 */
@EnabledIfEnvironmentVariable(named = "DATAMINE_IT_PG_HOST", matches = ".+")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:queries-pg-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.connection.sql.timeout=3s"
        })
class PostgresQueryTest {

    private static final String HOST = System.getenv("DATAMINE_IT_PG_HOST");
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("DATAMINE_IT_PG_PORT", "5432"));
    private static final String DB = System.getenv().getOrDefault("DATAMINE_IT_PG_DB", "postgres");
    private static final String USER = System.getenv().getOrDefault("DATAMINE_IT_PG_USER", "postgres");
    private static final String PASSWORD = System.getenv().getOrDefault("DATAMINE_IT_PG_PASSWORD", "");

    @LocalServerPort
    int port;

    @BeforeAll
    static void createSampleSchema() throws Exception {
        try (Connection c = ConnectionTester.open(spec(), 10);
                Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS it_query CASCADE");
            st.execute("CREATE SCHEMA it_query");
            st.execute("""
                    CREATE TABLE it_query.items (
                      id integer PRIMARY KEY, name varchar(40) NOT NULL, price numeric(10,2),
                      big numeric(30,0), added timestamp, notes text)""");
            st.execute("""
                    INSERT INTO it_query.items
                    SELECT g, 'item ' || g, g * 1.5, 123456789012345678901234567890, timestamp '2026-01-02 03:04:05', null
                      FROM generate_series(1, 30) g""");
            st.execute("CREATE SEQUENCE it_query.counter");
            // a function that writes: callable from a SELECT, stopped by the read-only transaction
            st.execute("""
                    CREATE FUNCTION it_query.add_item() RETURNS integer LANGUAGE plpgsql AS $$
                    BEGIN
                      INSERT INTO it_query.items (id, name) VALUES (999, 'sneaked in');
                      RETURN 1;
                    END $$""");
        }
    }

    @Test
    void runsReadOnlyQueriesWithLimitsAndRemembersThem() throws Exception {
        ApiClient api = new ApiClient(port);
        String id = create(api);
        String ivy = ApiClient.token("ivy", Permission.QUERY_RUN, Permission.CONNECTION_USE);

        // unqualified names refer to the chosen schema, whatever case it is typed in
        Response all =
                run(api, id, ivy, "select id, name, price, big, added, notes from items order by id", "IT_QUERY", null);
        assertThat(all.status()).as(String.valueOf(all.body())).isEqualTo(200);
        JsonNode r = all.body();
        assertThat(texts(r.get("columns"), "name")).containsExactly("id", "name", "price", "big", "added", "notes");
        assertThat(texts(r.get("columns"), "kind"))
                .containsExactly("INTEGER", "VARCHAR", "DECIMAL", "DECIMAL", "TIMESTAMP", "CLOB");
        assertThat(r.get("columns").get(0).get("numeric").asBoolean()).isTrue();
        assertThat(r.get("columns").get(1).get("numeric").asBoolean()).isFalse();
        assertThat(r.get("columns").get(1).get("type").asString()).isEqualTo("varchar(40)");
        assertThat(r.get("rowCount").asInt()).isEqualTo(30);
        assertThat(r.get("truncated").asBoolean()).isFalse();
        assertThat(r.get("rowLimit").asInt()).isEqualTo(1000);
        JsonNode first = r.get("rows").get(0);
        assertThat(first.get(0).asInt()).isEqualTo(1);
        assertThat(first.get(1).asString()).isEqualTo("item 1");
        assertThat(first.get(2).decimalValue()).isEqualByComparingTo("1.50");
        assertThat(first.get(3).asString()).as("30 digits").isEqualTo("123456789012345678901234567890");
        assertThat(first.get(4).asString()).startsWith("2026-01-02");
        assertThat(first.get(5).isNull()).isTrue();

        Response limited = run(api, id, ivy, "select * from it_query.items order by id;", null, 10);
        assertThat(limited.body().get("rowCount").asInt()).isEqualTo(10);
        assertThat(limited.body().get("truncated").asBoolean()).isTrue();
        assertThat(limited.body().get("rowLimit").asInt()).isEqualTo(10);

        Response plan = run(api, id, ivy, "explain select * from items where id = 7", "it_query", null);
        assertThat(texts(plan.body().get("columns"), "name")).containsExactly("QUERY PLAN");

        // in ordinary strings a backslash is a plain character
        Response backslash = run(api, id, ivy, "select 'a\\' as text, E'it\\'s' as escaped", null, null);
        assertThat(backslash.body().get("rows").get(0).get(0).asString()).isEqualTo("a\\");
        assertThat(backslash.body().get("rows").get(0).get(1).asString()).isEqualTo("it's");

        // the statement check refuses writes; the read-only transaction stops a function that writes
        assertThat(run(api, id, ivy, "delete from it_query.items", null, null).status())
                .isEqualTo(400);
        assertThat(run(api, id, ivy, "select nextval('it_query.counter')", null, null)
                        .detail())
                .contains("NEXTVAL is not allowed");
        Response sneaky = run(api, id, ivy, "select it_query.add_item()", null, null);
        assertThat(sneaky.status()).isEqualTo(400);
        assertThat(sneaky.detail()).contains("read-only transaction");
        assertThat(countItems()).isEqualTo(30);

        Response missing = run(api, id, ivy, "select * from no_such_table", null, null);
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.detail()).contains("no_such_table");
        assertThat(run(api, id, ivy, "select 1", "no_such_schema", null).status())
                .isEqualTo(404);

        // the time limit (3 s in this test) stops a slow query
        Response slow = run(api, id, ivy, "select pg_sleep(10)", null, null);
        assertThat(slow.status()).isEqualTo(504);
        assertThat(slow.detail()).contains("longer than 3 seconds");

        JsonNode history =
                api.call(HttpMethod.GET, "/api/queries/history", null, ivy).body();
        assertThat(texts(history, "outcome"))
                .startsWith("TIMEOUT", "FAILED", "FAILED", "FAILED", "REFUSED", "REFUSED", "SUCCESS");
        assertThat(history.get(6).get("rowCount").asInt()).isEqualTo(1);
        assertThat(history.get(history.size() - 1).get("schema").asString()).isEqualTo("IT_QUERY");
    }

    @Test
    void aRunningQueryCanBeStoppedAndEachPersonRunsTwoAtATime() throws Exception {
        ApiClient api = new ApiClient(port);
        String id = create(api);
        String max = ApiClient.token("max", Permission.QUERY_RUN, Permission.CONNECTION_USE);
        assertThat(run(api, id, max, "select 1", null, null).status()).isEqualTo(200);

        String runId = "stop-" + UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CompletableFuture<Response> stopped =
                CompletableFuture.supplyAsync(() -> run(api, id, max, "select pg_sleep(2.5)", null, null, runId), pool);
        CompletableFuture<Response> second =
                CompletableFuture.supplyAsync(() -> run(api, id, max, "select pg_sleep(1.5)", null, null), pool);
        pool.shutdown();
        Thread.sleep(700);
        Response third = run(api, id, max, "select 1", null, null);
        assertThat(third.status()).as(String.valueOf(third.body())).isEqualTo(429);
        assertThat(third.detail()).startsWith("You have 2 queries running already");

        // another person cannot stop it
        String other = ApiClient.token("nina", Permission.QUERY_RUN, Permission.CONNECTION_USE);
        assertThat(api.call(HttpMethod.POST, "/api/queries/running/" + runId + "/stop", null, other)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.POST, "/api/queries/running/" + runId + "/stop", null, max)
                        .status())
                .isEqualTo(204);
        Response result = stopped.get();
        assertThat(result.status()).isEqualTo(409);
        assertThat(result.detail()).isEqualTo("The query was stopped");
        assertThat(second.get().status()).isEqualTo(200);
        assertThat(api.call(HttpMethod.GET, "/api/queries/history", null, max)
                        .body()
                        .toString())
                .contains("\"outcome\":\"STOPPED\"");
    }

    // ------------------------------------------------------------------ helpers

    private static ConnectionSpec spec() {
        return new ConnectionSpec(DatabaseType.POSTGRESQL, HOST, PORT, DB, USER, PASSWORD, false, null, null, Map.of());
    }

    private static int countItems() throws Exception {
        try (Connection c = ConnectionTester.open(spec(), 10);
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("select count(*) from it_query.items")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static String create(ApiClient api) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Query PG " + UUID.randomUUID().toString().substring(0, 8));
        body.put("type", "POSTGRESQL");
        body.put("host", HOST);
        body.put("port", PORT);
        body.put("database", DB);
        body.put("username", USER);
        body.put("password", PASSWORD);
        body.put("tags", new ArrayList<>(List.of("it")));
        Response r = api.call(HttpMethod.POST, "/api/connections", body, ApiClient.admin());
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body().get("id").asString();
    }

    private static Response run(ApiClient api, String id, String token, String sql, String schema, Integer maxRows) {
        return run(api, id, token, sql, schema, maxRows, null);
    }

    private static Response run(
            ApiClient api, String id, String token, String sql, String schema, Integer maxRows, String runId) {
        Map<String, Object> body = new HashMap<>();
        body.put("sql", sql);
        body.put("schema", schema);
        body.put("maxRows", maxRows);
        body.put("runId", runId);
        return api.call(HttpMethod.POST, "/api/connections/" + id + "/query", body, token);
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get(field).asString()));
        return out;
    }
}
