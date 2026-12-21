package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.security.Permission;
import com.datamine.connection.ApiClient.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The connection-service API over real HTTP with the real security chain and an in-memory platform database.
 * Nothing here needs a real target database: tests that connect point at a closed local port.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:connections-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.connection.test-timeout=3s"
        })
class ConnectionApiTest {

    /** Nothing listens here, so connecting fails at once with "connection refused". */
    private static final int CLOSED_PORT = 1;

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    SecretCipher cipher;

    ApiClient api;
    String admin;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    @Test
    void typesListTheFourEnginesForAnySignedInUser() {
        Response r = api.call(HttpMethod.GET, "/api/connections/types", null, ApiClient.token("nobody"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().size()).isEqualTo(4);
        JsonNode oracle = r.body().get(0);
        assertThat(oracle.get("type").asString()).isEqualTo("ORACLE");
        assertThat(oracle.get("defaultPort").asInt()).isEqualTo(1521);
        assertThat(oracle.get("databaseLabel").asString()).isEqualTo("Service name / SID");
        assertThat(api.call(HttpMethod.GET, "/api/connections/types", null, null)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void passwordsAndSensitivePropertiesAreEncryptedAtRestAndNeverReturned() {
        Map<String, Object> body = request(unique("Secure"));
        body.put("password", "Pl@intext-Pw");
        body.put("properties", Map.of("sslpassword", "Key-Pass-123", "ApplicationName", "DataMine test"));
        Response created = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(created.status()).isEqualTo(201);
        JsonNode dto = created.body();
        String id = dto.get("id").asString();
        assertThat(dto.has("password")).isFalse();
        assertThat(dto.get("hasPassword").asBoolean()).isTrue();
        assertThat(dto.get("properties").get("sslpassword").asString()).isEqualTo("********");
        assertThat(dto.get("properties").get("ApplicationName").asString()).isEqualTo("DataMine test");
        assertThat(dto.get("jdbcUrl").asString()).isEqualTo("jdbc:postgresql://localhost:" + CLOSED_PORT + "/app");
        assertThat(dto.toString()).doesNotContain("Pl@intext-Pw").doesNotContain("Key-Pass-123");

        String storedPassword =
                jdbc.queryForObject("select password_secret from connection_profile where id = ?", String.class, id);
        String storedProperty = jdbc.queryForObject(
                "select prop_value from connection_property where connection_id = ? and prop_key = 'sslpassword'",
                String.class,
                id);
        // encrypted, with the id of the key that encrypted them
        assertThat(storedPassword).startsWith("v2:" + cipher.keyId() + ":").doesNotContain("Pl@intext");
        assertThat(storedProperty).startsWith("v2:" + cipher.keyId() + ":").doesNotContain("Key-Pass");

        // edit without re-entering secrets: the stored ciphertexts stay as they are
        body.put("password", "");
        body.put("properties", Map.of("sslpassword", "********", "ApplicationName", "renamed"));
        body.put("description", "edited");
        Response updated = api.call(HttpMethod.PUT, "/api/connections/" + id, body, admin);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("properties").get("ApplicationName").asString())
                .isEqualTo("renamed");
        assertThat(jdbc.queryForObject("select password_secret from connection_profile where id = ?", String.class, id))
                .isEqualTo(storedPassword);

        // the internal endpoint hands the decrypted values to other services
        Response internal = api.call(
                HttpMethod.GET,
                "/internal/connections/" + id,
                null,
                ApiClient.token("svc", Permission.CONNECTION_USE),
                Map.of("X-Internal-Key", ApiClient.INTERNAL_KEY));
        assertThat(internal.status()).isEqualTo(200);
        assertThat(internal.body().get("password").asString()).isEqualTo("Pl@intext-Pw");
        assertThat(internal.body().get("properties").get("sslpassword").asString())
                .isEqualTo("Key-Pass-123");
        assertThat(internal.body().get("jdbcUrl").asString()).startsWith("jdbc:postgresql://localhost:");
        assertThat(internal.headers().getCacheControl()).contains("no-store");
    }

    @Test
    void theInternalEndpointNeedsTheServiceKeyAndAUserWhoMayUseConnections() {
        String id = create(unique("Internal")).get("id").asString();
        String path = "/internal/connections/" + id;
        Map<String, String> key = Map.of("X-Internal-Key", ApiClient.INTERNAL_KEY);

        assertThat(api.call(HttpMethod.GET, path, null, admin).status()).isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, path, null, admin, Map.of("X-Internal-Key", "wrong-key"))
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, path, null, null, key).status()).isEqualTo(401);
        assertThat(api.call(HttpMethod.GET, path, null, ApiClient.token("v", Permission.CONNECTION_READ), key)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, path, null, admin, key).status()).isEqualTo(200);
    }

    @Test
    void aSecretCopiedToAnotherProfileCannotBeDecrypted() {
        String a = create(unique("Copy-A")).get("id").asString();
        String b = create(unique("Copy-B")).get("id").asString();
        String secretOfA =
                jdbc.queryForObject("select password_secret from connection_profile where id = ?", String.class, a);
        jdbc.update("update connection_profile set password_secret = ? where id = ?", secretOfA, b);

        Response r = api.call(HttpMethod.POST, "/api/connections/" + b + "/test", null, admin);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.detail()).contains("cannot be decrypted").contains("enter the password again");
    }

    @Test
    void theFormIsValidatedFieldByField() {
        Map<String, Object> body = request("");
        body.put("host", "db.local/app?socketFactory=x");
        body.put("port", 70000);
        Response r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.error("name")).isEqualTo("Give the connection a name");
        assertThat(r.error("port")).isEqualTo("Port must be between 1 and 65535");

        body = request(unique("Rules"));
        body.put("host", "db.local/app?socketFactory=x");
        body.put("database", "app;integratedSecurity=true");
        body.put("properties", Map.of("socketFactory", "evil.Factory"));
        r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.error("host")).contains("only a host name");
        assertThat(r.error("database")).contains("letters, digits");
        assertThat(r.error("properties")).contains("socketFactory").contains("not allowed");
        assertThat(r.detail()).startsWith("host:").contains("(and 2 more)");

        body = request(unique("Url"));
        body.put("host", null);
        body.put("jdbcUrlOverride", "jdbc:h2:mem:x");
        r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.error("jdbcUrlOverride")).contains("must start with jdbc:postgresql:");

        body = request(unique("NoHost"));
        body.put("host", " ");
        body.put("type", "ORACLE");
        body.put("database", null);
        r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.error("host")).isEqualTo("Host is required");
        assertThat(r.error("database")).isEqualTo("Service name / SID is required");

        body = request(unique("Masked"));
        body.put("properties", Map.of("sslpassword", "********"));
        r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.error("properties")).isEqualTo("Enter a value for sslpassword");
    }

    @Test
    void namesAreUniqueIgnoringCaseAndDefaultsAreFilledIn() {
        String name = unique("Analytics");
        Map<String, Object> body = request(name);
        body.put("port", null);
        body.put("environment", null);
        body.put("tags", List.of(" HR ", "core", "hr", " "));
        JsonNode dto =
                api.call(HttpMethod.POST, "/api/connections", body, admin).body();
        assertThat(dto.get("port").asInt()).isEqualTo(5432);
        assertThat(dto.get("environment").asString()).isEqualTo("DEV");
        assertThat(dto.get("tags").toString()).isEqualTo("[\"core\",\"hr\"]");
        assertThat(dto.get("oracleConnectMode").isNull()).isTrue();
        assertThat(dto.get("createdBy").asString()).isEqualTo("admin");

        Response dup = api.call(HttpMethod.POST, "/api/connections", request(name.toUpperCase()), admin);
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.detail()).contains("already exists");

        Map<String, Object> oracle = request(unique("Ora"));
        oracle.put("type", "ORACLE");
        oracle.put("database", "FREEPDB1");
        JsonNode ora =
                api.call(HttpMethod.POST, "/api/connections", oracle, admin).body();
        assertThat(ora.get("oracleConnectMode").asString()).isEqualTo("SERVICE_NAME");
        assertThat(ora.get("jdbcUrl").asString()).isEqualTo("jdbc:oracle:thin:@//localhost:1/FREEPDB1");
    }

    @Test
    void permissionsAreEnforced() {
        String id = create(unique("Perms")).get("id").asString();
        String viewer = ApiClient.token("viewer", Permission.CONNECTION_READ);
        String nobody = ApiClient.token("nobody", Permission.DASHBOARD_VIEW);

        assertThat(api.call(HttpMethod.GET, "/api/connections", null, viewer).status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.GET, "/api/connections/" + id, null, viewer)
                        .status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.POST, "/api/connections", request(unique("X")), viewer)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.DELETE, "/api/connections/" + id, null, viewer)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/connections/test", request("t"), viewer)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/connections/" + id + "/test", null, viewer)
                        .status())
                .isEqualTo(403);
        Response explorer = api.call(HttpMethod.GET, "/api/connections/" + id + "/schemas", null, viewer);
        assertThat(explorer.status()).isEqualTo(403);
        assertThat(explorer.detail()).isEqualTo("You do not have permission to perform this action");
        assertThat(explorer.body().get("instance").asString()).isEqualTo("/api/connections/" + id + "/schemas");

        assertThat(api.call(HttpMethod.GET, "/api/connections", null, nobody).status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/connections/stats", null, nobody)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/connections", null, null).status())
                .isEqualTo(401);
    }

    @Test
    void testsReportFailuresAndTheirOutcomeIsStored() {
        // an unsaved draft: the name may still be empty
        Map<String, Object> draft = request(null);
        Response t = api.call(HttpMethod.POST, "/api/connections/test", draft, admin);
        assertThat(t.status()).isEqualTo(200);
        assertThat(t.body().get("success").asBoolean()).isFalse();
        assertThat(t.body().get("message").asString()).isNotBlank();
        assertThat(t.body().get("jdbcUrl").asString()).isEqualTo("jdbc:postgresql://localhost:1/app");

        Map<String, Object> body = request(unique("Down"));
        String id = create(body).get("id").asString();
        Response saved = api.call(HttpMethod.POST, "/api/connections/" + id + "/test", null, admin);
        assertThat(saved.body().get("success").asBoolean()).isFalse();
        JsonNode dto =
                api.call(HttpMethod.GET, "/api/connections/" + id, null, admin).body();
        assertThat(dto.get("lastTestStatus").asString()).isEqualTo("FAILED");
        assertThat(dto.get("lastTestedAt").isNull()).isFalse();

        // the edit form tests with the stored password when it is left blank
        Response edit = api.call(HttpMethod.POST, "/api/connections/test?connectionId=" + id, body, admin);
        assertThat(edit.status()).isEqualTo(200);

        // changing where the connection points makes the old outcome meaningless
        body.put("host", "127.0.0.1");
        api.call(HttpMethod.PUT, "/api/connections/" + id, body, admin);
        dto = api.call(HttpMethod.GET, "/api/connections/" + id, null, admin).body();
        assertThat(dto.get("lastTestStatus").isNull()).isTrue();
        // ...but a description change does not (the edit form leaves the password blank to keep it)
        api.call(HttpMethod.POST, "/api/connections/" + id + "/test", null, admin);
        body.put("password", "");
        body.put("description", "only words");
        api.call(HttpMethod.PUT, "/api/connections/" + id, body, admin);
        dto = api.call(HttpMethod.GET, "/api/connections/" + id, null, admin).body();
        assertThat(dto.get("lastTestStatus").asString()).isEqualTo("FAILED");
    }

    @Test
    void theExplorerExplainsWhyItCannotReachTheDatabase() {
        String name = unique("Unreachable");
        String id = create(name).get("id").asString();
        Response r = api.call(HttpMethod.GET, "/api/connections/" + id + "/schemas", null, admin);
        assertThat(r.status()).isEqualTo(502);
        assertThat(r.detail()).startsWith("Could not read from " + name + ":");

        Response missing = api.call(HttpMethod.GET, "/api/connections/" + UUID.randomUUID() + "/tables", null, admin);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.detail()).contains("was not found");
    }

    @Test
    void listFiltersAndStatsCountByTypeEnvironmentAndHealth() {
        String tag = "t" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> prod = request(unique("Filter-Prod"));
        prod.put("environment", "PROD");
        prod.put("tags", List.of(tag));
        create(prod);
        Map<String, Object> dev = request(unique("Filter-Dev"));
        dev.put("tags", List.of(tag));
        create(dev);

        Response bySearch = api.call(HttpMethod.GET, "/api/connections?search=" + tag, null, admin);
        assertThat(bySearch.body().size()).isEqualTo(2);
        Response byEnv = api.call(HttpMethod.GET, "/api/connections?search=" + tag + "&environment=prod", null, admin);
        assertThat(byEnv.body().size()).isEqualTo(1);
        assertThat(api.call(HttpMethod.GET, "/api/connections?type=postgres&search=" + tag, null, admin)
                        .body()
                        .size())
                .isEqualTo(2);
        assertThat(api.call(HttpMethod.GET, "/api/connections?type=mysql", null, admin)
                        .status())
                .isEqualTo(400);

        Response stats = api.call(HttpMethod.GET, "/api/connections/stats", null, admin);
        assertThat(stats.status()).isEqualTo(200);
        JsonNode s = stats.body();
        assertThat(s.get("byType").size()).isEqualTo(4);
        assertThat(s.get("byEnvironment").size()).isEqualTo(4);
        assertThat(s.get("byEnvironment").get("PROD").asLong()).isPositive();
        assertThat(s.get("healthy").asLong()
                        + s.get("failing").asLong()
                        + s.get("untested").asLong())
                .isEqualTo(s.get("total").asLong());
    }

    @Test
    void deleteRemovesTheProfileAndItsSecrets() {
        Map<String, Object> body = request(unique("Gone"));
        body.put("properties", Map.of("sslpassword", "x-secret"));
        String id = create(body).get("id").asString();
        assertThat(api.call(HttpMethod.DELETE, "/api/connections/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(api.call(HttpMethod.GET, "/api/connections/" + id, null, admin)
                        .status())
                .isEqualTo(404);
        assertThat(jdbc.queryForObject(
                        "select count(*) from connection_property where connection_id = ?", Integer.class, id))
                .isZero();
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode create(String name) {
        return create(request(name));
    }

    private JsonNode create(Map<String, Object> body) {
        Response r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body();
    }

    private static Map<String, Object> request(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("type", "POSTGRESQL");
        body.put("host", "localhost");
        body.put("port", CLOSED_PORT);
        body.put("database", "app");
        body.put("username", "tester");
        body.put("password", "secret-pw");
        body.put("environment", "DEV");
        body.put("ssl", false);
        body.put("properties", Map.of());
        body.put("tags", new ArrayList<>());
        return body;
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
