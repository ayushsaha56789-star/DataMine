package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.crypto.LegacyValues;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * After a key change (the key used before is an older key here): saved passwords on older keys, or saved by DataMine
 * 1.1 with its development key, are still read and move to the current key; one saved with a key this installation
 * does not have is named, and asked for again.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:connections-encryption-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.encryption.old-keys=" + EncryptionApiTest.KEY_BEFORE
        })
class EncryptionApiTest {

    static final String KEY_BEFORE = "the-key-used-before-0123";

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
    void savedPasswordsMoveToTheCurrentKeyAndThoseNoKeyOpensAreNamed() {
        create("Enc current", "pw-current");
        String before = create("Enc key before", "pw-before");
        String legacy = create("Enc saved by 1.1", "pw-legacy");
        String lost = create("Enc lost key", "pw-lost");
        String withProperty = create("Enc property", "pw-property");
        store(before, new SecretCipher(KEY_BEFORE).encrypt("pw-before", passwordContext(before)));
        store(legacy, LegacyValues.v1(LegacyValues.DEVELOPMENT_KEY, "pw-legacy", passwordContext(legacy)));
        store(lost, new SecretCipher("a-key-nobody-has-any-more").encrypt("pw-lost", passwordContext(lost)));
        jdbc.update(
                "update connection_property set prop_value = ? where connection_id = ? and prop_key = 'sslpassword'",
                LegacyValues.v1(
                        LegacyValues.DEVELOPMENT_KEY,
                        "ssl-legacy",
                        "connection:" + withProperty + ":property:sslpassword"),
                withProperty);

        Response status = api.call(HttpMethod.GET, "/api/connections/encryption", null, admin);
        assertThat(status.status()).isEqualTo(200);
        JsonNode s = status.body();
        assertThat(s.get("keyId").asString()).isEqualTo(cipher.keyId());
        assertThat(s.get("olderKeys").asInt()).isEqualTo(1);
        assertThat(s.get("current").asLong()).isEqualTo(1);
        assertThat(s.get("older").asLong()).isEqualTo(3);
        assertThat(s.get("unreadable").asLong()).isEqualTo(1);
        assertThat(s.get("unreadableNames").get(0).asString()).isEqualTo("Enc lost key");

        Response moved = api.call(HttpMethod.POST, "/api/connections/encryption/re-encrypt", null, admin);
        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.body().get("moved").asLong()).isEqualTo(3);
        JsonNode after = moved.body().get("status");
        assertThat(after.get("current").asLong()).isEqualTo(4);
        assertThat(after.get("older").asLong()).isZero();
        assertThat(after.get("unreadable").asLong()).isEqualTo(1);
        for (String id : List.of(before, legacy)) {
            assertThat(stored(id)).startsWith("v2:" + cipher.keyId() + ":");
        }
        assertThat(internal(before).get("password").asString()).isEqualTo("pw-before");
        assertThat(internal(legacy).get("password").asString()).isEqualTo("pw-legacy");
        assertThat(internal(withProperty).get("properties").get("sslpassword").asString())
                .isEqualTo("ssl-legacy");

        // nothing more to move; the lost one is left as it was, and asks for its password
        Response again = api.call(HttpMethod.POST, "/api/connections/encryption/re-encrypt", null, admin);
        assertThat(again.body().get("moved").asLong()).isZero();
        Response test = api.call(HttpMethod.POST, "/api/connections/" + lost + "/test", null, admin);
        assertThat(test.status()).isEqualTo(409);
        assertThat(test.detail()).contains("DATAMINE_ENCRYPTION_OLD_KEYS").contains("enter the password again");
    }

    @Test
    void onlyThoseWhoMonitorTheSystemSeeOrMoveTheKeys() {
        String viewer = ApiClient.token("viewer", Permission.CONNECTION_READ, Permission.CONNECTION_WRITE);
        assertThat(api.call(HttpMethod.GET, "/api/connections/encryption", null, viewer)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/connections/encryption/re-encrypt", null, viewer)
                        .status())
                .isEqualTo(403);
        String monitor = ApiClient.token("monitor", Permission.SYSTEM_MONITOR);
        assertThat(api.call(HttpMethod.GET, "/api/connections/encryption", null, monitor)
                        .status())
                .isEqualTo(200);
        assertThat(api.call(HttpMethod.GET, "/api/connections/encryption", null, null)
                        .status())
                .isEqualTo(401);
    }

    private String create(String name, String password) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("type", "POSTGRESQL");
        body.put("host", "localhost");
        body.put("port", 1);
        body.put("database", "app");
        body.put("username", "tester");
        body.put("password", password);
        body.put("environment", "DEV");
        body.put("ssl", false);
        body.put("properties", Map.of("sslpassword", "ssl-" + password));
        body.put("tags", List.of());
        Response r = api.call(HttpMethod.POST, "/api/connections", body, admin);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body().get("id").asString();
    }

    private void store(String id, String passwordSecret) {
        jdbc.update("update connection_profile set password_secret = ? where id = ?", passwordSecret, id);
    }

    private String stored(String id) {
        return jdbc.queryForObject("select password_secret from connection_profile where id = ?", String.class, id);
    }

    private JsonNode internal(String id) {
        Response r = api.call(
                HttpMethod.GET,
                "/internal/connections/" + id,
                null,
                ApiClient.token("svc", Permission.CONNECTION_USE),
                Map.of("X-Internal-Key", ApiClient.INTERNAL_KEY));
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private static String passwordContext(String id) {
        return "connection:" + id + ":password";
    }
}
