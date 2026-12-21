package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.crypto.LegacyValues;
import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.security.Permission;
import com.datamine.migration.ApiClient.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * After a key change: webhook addresses and signing secrets saved with an older key, or by DataMine 1.1 with its
 * development key, are still read and move to the current key; a webhook no key here opens is named.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-encryption-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.schedule-poll=0",
            "datamine.notify.webhook-poll=0",
            "datamine.notify.webhook-allowed-hosts=127.0.0.1",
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
        admin = ApiClient.token("admin", Permission.values());
    }

    @Test
    void webhooksMoveToTheCurrentKeyAndThoseNoKeyOpensAreNamed() {
        create("Hook current");
        long before = create("Hook key before");
        long legacy = create("Hook saved by 1.1");
        long lost = create("Hook lost key");
        seal(before, new SecretCipher(KEY_BEFORE), "http://127.0.0.1:1/before", "secret-before");
        String uid = uid(legacy);
        jdbc.update(
                "update webhook set url = ?, secret = ? where id = ?",
                LegacyValues.v1(LegacyValues.DEVELOPMENT_KEY, "http://127.0.0.1:1/legacy", uid + ":url"),
                LegacyValues.v1(LegacyValues.DEVELOPMENT_KEY, "secret-legacy", uid + ":secret"),
                legacy);
        seal(lost, new SecretCipher("a-key-nobody-has-any-more"), "http://127.0.0.1:1/lost", "secret-lost");

        JsonNode s = api.call(HttpMethod.GET, "/api/integrations/encryption", null, admin)
                .body();
        assertThat(s.get("keyId").asString()).isEqualTo(cipher.keyId());
        assertThat(s.get("olderKeys").asInt()).isEqualTo(1);
        assertThat(List.of(
                        s.get("current").asLong(),
                        s.get("older").asLong(),
                        s.get("unreadable").asLong()))
                .containsExactly(1L, 2L, 1L);
        assertThat(s.get("unreadableNames").get(0).asString()).isEqualTo("Hook lost key");

        Response moved = api.call(HttpMethod.POST, "/api/integrations/encryption/re-encrypt", null, admin);
        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.body().get("moved").asLong()).isEqualTo(2);
        JsonNode after = moved.body().get("status");
        assertThat(List.of(
                        after.get("current").asLong(),
                        after.get("older").asLong(),
                        after.get("unreadable").asLong()))
                .containsExactly(3L, 0L, 1L);

        Map<String, Object> row =
                jdbc.queryForMap("select uid, url, secret, url_hint from webhook where id = ?", legacy);
        assertThat((String) row.get("url")).startsWith("v2:" + cipher.keyId() + ":");
        assertThat(cipher.decrypt((String) row.get("url"), row.get("uid") + ":url"))
                .isEqualTo("http://127.0.0.1:1/legacy");
        assertThat(cipher.decrypt((String) row.get("secret"), row.get("uid") + ":secret"))
                .isEqualTo("secret-legacy");
        assertThat(cipher.decrypt(
                        jdbc.queryForObject("select secret from webhook where id = ?", String.class, before),
                        uid(before) + ":secret"))
                .isEqualTo("secret-before");
    }

    @Test
    void onlyThoseWhoMonitorTheSystemSeeOrMoveTheKeys() {
        String integrations = ApiClient.token("hooks", Permission.INTEGRATION_MANAGE);
        assertThat(api.call(HttpMethod.GET, "/api/integrations/encryption", null, integrations)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/integrations/encryption/re-encrypt", null, integrations)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(
                                HttpMethod.GET,
                                "/api/integrations/encryption",
                                null,
                                ApiClient.token("monitor", Permission.SYSTEM_MONITOR))
                        .status())
                .isEqualTo(200);
    }

    private long create(String name) {
        Response r = api.call(
                HttpMethod.POST,
                "/api/integrations/webhooks",
                Map.of("name", name, "kind", "JSON", "url", "http://127.0.0.1:1/hook", "events", List.of("RUN_FAILED")),
                admin);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body().get("webhook").get("id").asLong();
    }

    private void seal(long id, SecretCipher with, String url, String secret) {
        String uid = uid(id);
        jdbc.update(
                "update webhook set url = ?, secret = ? where id = ?",
                with.encrypt(url, uid + ":url"),
                with.encrypt(secret, uid + ":secret"),
                id);
    }

    private String uid(long id) {
        return jdbc.queryForObject("select uid from webhook where id = ?", String.class, id);
    }
}
