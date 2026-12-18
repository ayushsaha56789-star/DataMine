package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.security.Permission;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.migration.ApiClient.Response;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Data compares of real migrations between two schemas of a PostgreSQL: equal after a copy (with column settings
 * and many types), then every kind of difference found with its key, column and both values. Runs only when
 * DATAMINE_IT_PG_HOST is set.
 */
@EnabledIfEnvironmentVariable(named = "DATAMINE_IT_PG_HOST", matches = ".+")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-compare-test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
            "datamine.audit.enabled=false"
        })
class PostgresCompareTest {

    private static final String HOST = System.getenv("DATAMINE_IT_PG_HOST");
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("DATAMINE_IT_PG_PORT", "5432"));
    private static final String DB = System.getenv().getOrDefault("DATAMINE_IT_PG_DB", "postgres");
    private static final String USER = System.getenv().getOrDefault("DATAMINE_IT_PG_USER", "postgres");
    private static final String PASSWORD = System.getenv().getOrDefault("DATAMINE_IT_PG_PASSWORD", "");
    private static final ConnectionSpec SPEC =
            new ConnectionSpec(DatabaseType.POSTGRESQL, HOST, PORT, DB, USER, PASSWORD, false, null, null, Map.of());
    private static final int BIG_ROWS = 200_000;
    private static final Set<String> RUN_ENDED = Set.of("COMPLETED", "COMPLETED_WITH_WARNINGS", "FAILED", "STOPPED");

    static final FakeServices FAKE = FakeServices.start();

    static {
        FAKE.put("src", "Source PG", "POSTGRESQL", HOST, PORT, DB, USER, PASSWORD);
        FAKE.put("tgt", "Target PG", "POSTGRESQL", HOST, PORT, DB, USER, PASSWORD);
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("datamine.connections.service-url", FAKE::url);
        registry.add("datamine.migration.schema-service-url", FAKE::url);
    }

    @LocalServerPort
    int port;

    @BeforeAll
    static void createSource() throws Exception {
        sql(
                "DROP SCHEMA IF EXISTS cmp_src CASCADE",
                "DROP SCHEMA IF EXISTS cmp_tgt CASCADE",
                "DROP SCHEMA IF EXISTS cmp_tgt2 CASCADE",
                "DROP SCHEMA IF EXISTS cmp_tgt3 CASCADE",
                "CREATE SCHEMA cmp_src",
                "CREATE SCHEMA cmp_tgt",
                "CREATE SCHEMA cmp_tgt2",
                "CREATE SCHEMA cmp_tgt3",
                """
                CREATE TABLE cmp_src.items (
                  id integer PRIMARY KEY, name varchar(50), price numeric(10,2), stock integer, tags jsonb, doc xml,
                  code char(5), raw bytea, uid uuid, seen timestamp(3), at timestamptz, flag boolean,
                  ratio double precision, note text)""",
                """
                INSERT INTO cmp_src.items
                SELECT g, 'item ' || g, g * 10, g % 7, ('{"b": [1, 2], "a": ' || g || '}')::jsonb,
                       ('<item n="' || g || '"><x>' || g || '</x></item>')::xml, 'C' || g, decode('00ff' || lpad(to_hex(g), 4, '0'), 'hex'),
                       md5(g::text)::uuid, timestamp '2026-01-01 10:00:00.123' + g * interval '1 hour',
                       timestamptz '2026-01-01 10:00:00+02' + g * interval '1 day', g % 2 = 0, g / 3.0, repeat('n', g)
                  FROM generate_series(1, 60) g""",
                "INSERT INTO cmp_src.items (id, name) VALUES (61, '')",
                """
                CREATE TABLE cmp_src.lines (
                  order_id integer, line_no integer, qty integer NOT NULL, PRIMARY KEY (order_id, line_no))""",
                "INSERT INTO cmp_src.lines SELECT g / 10, g % 10, g FROM generate_series(10, 99) g",
                "CREATE TABLE cmp_src.nokey (id integer, kind varchar(20))",
                "INSERT INTO cmp_src.nokey VALUES (1, 'a'), (2, 'b'), (3, 'c')",
                "CREATE TABLE cmp_src.people (id integer PRIMARY KEY, email varchar(100), first_name varchar(30))",
                """
                INSERT INTO cmp_src.people VALUES (1, 'ann@example.com', 'Ann'), (2, 'bo@example.com', 'Bo'),
                  (3, 'cy@example.com', 'Cy')""",
                "CREATE TABLE cmp_src.big (id integer PRIMARY KEY, payload varchar(100))",
                "INSERT INTO cmp_src.big SELECT g, 'row ' || g FROM generate_series(1, " + BIG_ROWS + ") g",
                // a target that already holds a row the source does not have
                "CREATE TABLE cmp_tgt2.extra (id integer PRIMARY KEY, kind varchar(20))",
                "INSERT INTO cmp_tgt2.extra VALUES (99, 'only on the target')",
                "CREATE TABLE cmp_src.extra (id integer PRIMARY KEY, kind varchar(20))",
                "INSERT INTO cmp_src.extra VALUES (1, 'a'), (2, 'b')");
    }

    /** Equal after the copy; then a changed, a deleted and an added row are each reported, with keys and values. */
    @Test
    void findsEveryKindOfDifference() throws Exception {
        ApiClient api = new ApiClient(port);
        String admin = ApiClient.admin();
        Map<String, Object> body = request("Compare me", "cmp_tgt");
        body.put(
                "tables",
                List.of(
                        Map.of("sourceTable", "items"),
                        Map.of("sourceTable", "lines"),
                        Map.of("sourceTable", "nokey"),
                        Map.of(
                                "sourceTable",
                                "people",
                                "columns",
                                List.of(Map.of(
                                        "source",
                                        "email",
                                        "transforms",
                                        List.of(Map.of("type", "MASK", "keepLast", 4)))),
                                "computedColumns",
                                List.of(
                                        Map.of("target", "copied_at", "kind", "NOW"),
                                        Map.of(
                                                "target",
                                                "greeting",
                                                "kind",
                                                "TEMPLATE",
                                                "value",
                                                "Hello {first_name}")))));
        body.put("startNow", true);
        Response created = api.call(HttpMethod.POST, "/api/migrations", body, admin);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        long id = created.body().get("id").asLong();
        JsonNode run = waitForRun(api, admin, id);
        assertThat(run.get("status").asString()).as(run.toString()).isEqualTo("COMPLETED");
        assertThat(run.get("comparison").isNull()).isTrue();

        JsonNode equal = compare(api, admin, id);
        assertThat(equal.get("comparison").get("status").asString())
                .as(equal.toString())
                .isEqualTo("EQUAL");
        assertThat(equal.get("comparison").get("tablesEqual").asInt()).isEqualTo(4);
        assertThat(equal.get("comparison").get("rowsMatching").asLong()).isEqualTo(61 + 90 + 3);
        JsonNode items = table(equal, "items");
        assertThat(items.get("method").asString()).isEqualTo("KEYS");
        assertThat(items.get("matching").asLong()).isEqualTo(61);
        assertThat(items.get("sourceRows").asLong()).isEqualTo(61);
        assertThat(items.get("targetRows").asLong()).isEqualTo(61);
        JsonNode nokey = table(equal, "nokey");
        assertThat(nokey.get("method").asString()).isEqualTo("COUNT");
        assertThat(nokey.get("status").asString()).isEqualTo("EQUAL");
        assertThat(nokey.get("message").asString()).contains("No primary key");
        assertThat(table(equal, "people").get("status").asString()).isEqualTo("EQUAL");

        sql(
                "UPDATE cmp_tgt.items SET price = 99.99, tags = '{\"a\": 0}' WHERE id = 2",
                "DELETE FROM cmp_tgt.items WHERE id = 3",
                "INSERT INTO cmp_tgt.items (id, name) VALUES (1000, 'only on the target')",
                "UPDATE cmp_tgt.lines SET qty = 7 WHERE order_id = 1 AND line_no = 2",
                "DELETE FROM cmp_tgt.nokey WHERE id = 1",
                "UPDATE cmp_tgt.people SET email = 'ann@example.com' WHERE id = 1");
        JsonNode diff = compare(api, admin, id);
        JsonNode summary = diff.get("comparison");
        assertThat(summary.get("status").asString()).as(diff.toString()).isEqualTo("DIFFERENT");
        assertThat(summary.get("tablesDifferent").asInt()).isEqualTo(4);
        assertThat(diff.get("valuesHidden").asBoolean()).isFalse();

        items = table(diff, "items");
        assertThat(items.get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(items.get("matching").asLong()).isEqualTo(59);
        assertThat(items.get("missing").asLong()).isEqualTo(1);
        assertThat(items.get("different").asLong()).isEqualTo(1);
        assertThat(items.get("extra").asLong()).isEqualTo(1);
        assertThat(items.get("columns").get("price").asLong()).isEqualTo(1);
        assertThat(items.get("columns").get("tags").asLong()).isEqualTo(1);
        JsonNode changed = sample(items, "DIFFERENT");
        assertThat(changed.get("key").asString()).isEqualTo("id=2");
        JsonNode price = changed.get("columns").get(0);
        assertThat(price.get("column").asString()).isEqualTo("price");
        assertThat(price.get("source").asString()).isEqualTo("20.00");
        assertThat(price.get("target").asString()).isEqualTo("99.99");
        assertThat(sample(items, "MISSING").get("key").asString()).isEqualTo("id=3");
        assertThat(sample(items, "EXTRA").get("key").asString()).isEqualTo("id=1000");

        JsonNode lines = table(diff, "lines");
        assertThat(lines.get("different").asLong()).isEqualTo(1);
        JsonNode qty = sample(lines, "DIFFERENT");
        assertThat(qty.get("key").asString()).isEqualTo("order_id=1, line_no=2");
        assertThat(qty.get("columns").get(0).get("source").asString()).isEqualTo("12");
        assertThat(qty.get("columns").get(0).get("target").asString()).isEqualTo("7");

        nokey = table(diff, "nokey");
        assertThat(nokey.get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(nokey.get("missing").asLong()).isEqualTo(1);

        // compared after the mask (the time of the copy is not compared: it is new on every copy)
        JsonNode people = table(diff, "people");
        assertThat(people.get("different").asLong()).isEqualTo(1);
        JsonNode email = sample(people, "DIFFERENT").get("columns").get(0);
        assertThat(email.get("column").asString()).isEqualTo("email");
        assertThat(email.get("source").asString()).isEqualTo("***********.com");
        assertThat(email.get("target").asString()).isEqualTo("ann@example.com");

        // without CONNECTION_USE: counts and columns, no keys or values
        String viewer = ApiClient.token("viewer", Permission.MIGRATION_READ);
        long cid = summary.get("id").asLong();
        JsonNode hidden = api.call(HttpMethod.GET, "/api/migrations/" + id + "/comparisons/" + cid, null, viewer)
                .body();
        assertThat(hidden.get("valuesHidden").asBoolean()).isTrue();
        JsonNode hiddenSample = sample(table(hidden, "items"), "DIFFERENT");
        assertThat(hiddenSample.get("key").isNull()).isTrue();
        assertThat(hiddenSample.get("columns").get(0).get("column").asString()).isEqualTo("price");
        assertThat(hiddenSample.get("columns").get(0).get("source").isNull()).isTrue();
        assertThat(api.call(HttpMethod.POST, "/api/migrations/" + id + "/compare", null, viewer)
                        .status())
                .isEqualTo(403);

        JsonNode list = api.call(HttpMethod.GET, "/api/migrations/" + id + "/comparisons", null, viewer)
                .body();
        assertThat(list.get("totalElements").asLong()).isEqualTo(2);
        assertThat(list.get("content").get(0).get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(list.get("content").get(1).get("status").asString()).isEqualTo("EQUAL");
        JsonNode detail =
                api.call(HttpMethod.GET, "/api/migrations/" + id, null, viewer).body();
        assertThat(detail.get("comparison").get("id").asLong()).isEqualTo(cid);
        assertThat(messages(api, admin, id)).anyMatch(m -> m.startsWith("Data compare finished"));
        assertThat(api.call(HttpMethod.GET, "/api/migrations/" + id + "/comparisons/999999", null, admin)
                        .status())
                .isEqualTo(404);

        assertThat(api.call(HttpMethod.DELETE, "/api/migrations/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(api.call(HttpMethod.GET, "/api/migrations/" + id + "/comparisons/" + cid, null, admin)
                        .status())
                .isEqualTo(404);
    }

    /** With the option on, every run ends with a compare; differences make the run "completed with warnings". */
    @Test
    void comparesAfterEveryRun() throws Exception {
        ApiClient api = new ApiClient(port);
        String admin = ApiClient.admin();
        Map<String, Object> body = request("Compare after run", "cmp_tgt2");
        body.put("tables", List.of(Map.of("sourceTable", "extra")));
        body.put("options", Map.of("loadMode", "APPEND", "compareAfterRun", true));
        body.put("startNow", true);
        Response created = api.call(HttpMethod.POST, "/api/migrations", body, admin);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(created.body().get("options").get("compareAfterRun").asBoolean())
                .isTrue();
        long id = created.body().get("id").asLong();

        JsonNode run = waitForRun(api, admin, id);
        assertThat(run.get("status").asString()).as(run.toString()).isEqualTo("COMPLETED_WITH_WARNINGS");
        JsonNode comparison = run.get("comparison");
        assertThat(comparison.get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(comparison.get("afterRun").asBoolean()).isTrue();
        assertThat(comparison.get("run").asInt()).isEqualTo(1);
        assertThat(comparison.get("rowsExtra").asLong()).isEqualTo(1);
        assertThat(messages(api, admin, id)).anyMatch(m -> m.contains("1 extra on the target"));

        sql("DELETE FROM cmp_tgt2.extra");
        Response again = api.call(HttpMethod.POST, "/api/migrations/" + id + "/start", null, admin);
        assertThat(again.status()).as(String.valueOf(again.body())).isEqualTo(200);
        run = waitForRun(api, admin, id);
        assertThat(run.get("status").asString()).as(run.toString()).isEqualTo("COMPLETED");
        assertThat(run.get("comparison").get("status").asString()).isEqualTo("EQUAL");
        assertThat(run.get("comparison").get("run").asInt()).isEqualTo(2);
    }

    /** A compare can be stopped; while it runs, the migration cannot start or be deleted, nor a second compare. */
    @Test
    void stopsAndBlocksRunsMeanwhile() throws Exception {
        ApiClient api = new ApiClient(port);
        String admin = ApiClient.admin();
        Map<String, Object> body = request("Big compare", "cmp_tgt3");
        body.put("tables", List.of(Map.of("sourceTable", "big")));
        body.put("options", Map.of("chunkSize", 5000));
        body.put("startNow", true);
        Response created = api.call(HttpMethod.POST, "/api/migrations", body, admin);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        long id = created.body().get("id").asLong();
        assertThat(waitForRun(api, admin, id).get("status").asString()).isEqualTo("COMPLETED");

        Response started = api.call(HttpMethod.POST, "/api/migrations/" + id + "/compare", null, admin);
        assertThat(started.status()).as(String.valueOf(started.body())).isEqualTo(202);
        long cid = started.body().get("comparison").get("id").asLong();
        assertThat(started.body().get("comparison").get("status").asString()).isEqualTo("RUNNING");
        assertThat(api.call(HttpMethod.POST, "/api/migrations/" + id + "/compare", null, admin)
                        .status())
                .isEqualTo(409);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/" + id + "/start", null, admin)
                        .status())
                .isEqualTo(409);
        assertThat(api.call(HttpMethod.DELETE, "/api/migrations/" + id, null, admin)
                        .status())
                .isEqualTo(409);

        String operator = ApiClient.token("op", Permission.MIGRATION_READ, Permission.MIGRATION_RUN);
        Response stop =
                api.call(HttpMethod.POST, "/api/migrations/" + id + "/comparisons/" + cid + "/stop", null, operator);
        assertThat(stop.status()).as(String.valueOf(stop.body())).isEqualTo(200);
        JsonNode stopped = waitForCompare(api, admin, id, cid);
        assertThat(stopped.get("comparison").get("status").asString()).isEqualTo("STOPPED");
        assertThat(stopped.get("comparison").get("message").asString()).isEqualTo("Stopped by op");
        assertThat(stopped.get("comparison").get("rowsCompared").asLong()).isLessThan(BIG_ROWS);
        assertThat(api.call(HttpMethod.POST, "/api/migrations/" + id + "/comparisons/" + cid + "/stop", null, operator)
                        .status())
                .isEqualTo(409);

        // the whole table, now to the end
        JsonNode full = compare(api, admin, id);
        assertThat(full.get("comparison").get("status").asString()).isEqualTo("EQUAL");
        assertThat(full.get("comparison").get("rowsMatching").asLong()).isEqualTo(BIG_ROWS);
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> request(String name, String targetSchema) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("sourceConnectionId", "src");
        body.put("sourceSchema", "cmp_src");
        body.put("targetConnectionId", "tgt");
        body.put("targetSchema", targetSchema);
        return body;
    }

    /** Starts a compare and waits for its end. */
    private static JsonNode compare(ApiClient api, String token, long id) {
        Response r = api.call(HttpMethod.POST, "/api/migrations/" + id + "/compare", null, token);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(202);
        return waitForCompare(
                api, token, id, r.body().get("comparison").get("id").asLong());
    }

    private static JsonNode waitForCompare(ApiClient api, String token, long id, long cid) {
        long deadline = System.currentTimeMillis() + 120_000;
        String path = "/api/migrations/" + id + "/comparisons/" + cid;
        JsonNode c = api.call(HttpMethod.GET, path, null, token).body();
        while (c.get("comparison").get("status").asString().equals("RUNNING")
                && System.currentTimeMillis() < deadline) {
            pause();
            c = api.call(HttpMethod.GET, path, null, token).body();
        }
        return c;
    }

    private static JsonNode waitForRun(ApiClient api, String token, long id) {
        long deadline = System.currentTimeMillis() + 120_000;
        JsonNode m =
                api.call(HttpMethod.GET, "/api/migrations/" + id, null, token).body();
        while (!RUN_ENDED.contains(m.get("status").asString()) && System.currentTimeMillis() < deadline) {
            pause();
            m = api.call(HttpMethod.GET, "/api/migrations/" + id, null, token).body();
        }
        return m;
    }

    private static JsonNode table(JsonNode comparison, String sourceTable) {
        for (JsonNode t : comparison.get("tables")) {
            if (t.get("sourceTable").asString().equalsIgnoreCase(sourceTable)) return t;
        }
        throw new AssertionError("No table " + sourceTable + " in " + comparison);
    }

    private static JsonNode sample(JsonNode table, String kind) {
        for (JsonNode s : table.get("samples")) {
            if (s.get("kind").asString().equals(kind)) return s;
        }
        throw new AssertionError("No " + kind + " sample in " + table);
    }

    private static List<String> messages(ApiClient api, String token, long id) {
        List<String> messages = new ArrayList<>();
        api.call(HttpMethod.GET, "/api/migrations/" + id + "/logs", null, token)
                .body()
                .forEach(l -> messages.add(l.get("message").asString()));
        return messages;
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sql(String... statements) throws Exception {
        try (Connection c = ConnectionTester.open(SPEC, 10);
                Statement st = c.createStatement()) {
            for (String s : statements) st.execute(s);
        }
    }
}
