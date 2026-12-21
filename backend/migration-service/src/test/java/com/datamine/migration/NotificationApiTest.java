package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.security.Permission;
import com.datamine.dialect.DatabaseType;
import com.datamine.migration.ApiClient.Response;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.Notification;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.domain.WebhookDelivery;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.NotificationRepository;
import com.datamine.migration.repository.ScheduleRepository;
import com.datamine.migration.repository.WatchRepository;
import com.datamine.migration.repository.WebhookDeliveryRepository;
import com.datamine.migration.repository.WebhookRepository;
import com.datamine.migration.service.ScheduleRunner;
import com.datamine.migration.service.WebhookDispatcher;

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

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Messages in the app, watching, and webhooks over the real API, with a webhook receiver on 127.0.0.1 (allowed by
 * {@code webhook-allowed-hosts}) and the other services replaced by a fake. The dispatcher's own timer is off: the
 * tests send due deliveries with {@code tick()} and move the service's clock to make retries due.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:migration-notify-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.migration.connect-timeout=3s",
            "datamine.migration.schedule-poll=0",
            "datamine.notify.webhook-poll=0",
            "datamine.notify.public-url=https://datamine.example.com/",
            "datamine.notify.webhook-allowed-hosts=127.0.0.1",
            "datamine.notify.webhook-retries=15s,1m",
            "datamine.notify.webhook-failures-before-pause=2"
        })
class NotificationApiTest {

    static final FakeServices FAKE = FakeServices.start();
    static final WebhookReceiver RECEIVER = WebhookReceiver.start();
    private static final JsonMapper JSON = JsonMapper.builder().build();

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
    SecretCipher cipher;

    @Autowired
    WebhookDispatcher dispatcher;

    @Autowired
    ScheduleRunner runner;

    @Autowired
    MigrationRepository migrations;

    @Autowired
    ScheduleRepository schedules;

    @Autowired
    NotificationRepository notifications;

    @Autowired
    WatchRepository watches;

    @Autowired
    WebhookRepository webhooks;

    @Autowired
    WebhookDeliveryRepository deliveries;

    ApiClient api;
    String admin;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        admin = ApiClient.admin();
    }

    /** Webhooks of one test must not receive the events of the next. */
    @AfterEach
    void cleanUp() {
        deliveries.deleteAll();
        webhooks.deleteAll();
        notifications.deleteAll();
        watches.deleteAll();
        schedules.deleteAll();
    }

    @Test
    void aFailedRunReachesWhoStartedItItsWatchersAndTheWebhooks() throws Exception {
        long id = migration("Watched");
        String sam =
                ApiClient.token("sam", Permission.MIGRATION_READ, Permission.MIGRATION_RUN, Permission.CONNECTION_USE);
        String wendy = ApiClient.token("wendy", Permission.MIGRATION_READ);
        String watch = "/api/migrations/" + id + "/watch";

        Response w = api.call(HttpMethod.PUT, watch, null, wendy);
        assertThat(w.status()).as(String.valueOf(w.body())).isEqualTo(200);
        assertThat(w.body().get("watching").asBoolean()).isTrue();
        assertThat(w.body().get("watchers").asInt()).isEqualTo(1);
        assertThat(api.call(HttpMethod.PUT, watch, null, wendy)
                        .body()
                        .get("watchers")
                        .asInt())
                .isEqualTo(1); // twice is still once
        assertThat(api.call(HttpMethod.PUT, watch, null, sam)
                        .body()
                        .get("watchers")
                        .asInt())
                .isEqualTo(2);
        assertThat(api.call(HttpMethod.PUT, "/api/migrations/99999/watch", null, wendy)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.PUT, watch, null, ApiClient.token("nobody"))
                        .status())
                .isEqualTo(403);
        assertThat(detail(id, wendy).get("watching").asBoolean()).isTrue();
        assertThat(detail(id, admin).get("watching").asBoolean()).isFalse();
        assertThat(detail(id, admin).get("watchers").asInt()).isEqualTo(2);

        String failures = "/hooks/" + UUID.randomUUID();
        String completions = "/hooks/" + UUID.randomUUID();
        JsonNode created = createWebhook("Ops", "JSON", RECEIVER.url(failures), List.of("RUN_FAILED", "RUN_STOPPED"));
        String secret = created.get("secret").asString();
        long webhookId = created.get("webhook").get("id").asLong();
        createWebhook("Wins only", "SLACK", RECEIVER.url(completions), List.of("RUN_COMPLETED"));

        Response start = api.call(HttpMethod.POST, "/api/migrations/" + id + "/start", null, sam);
        assertThat(start.status()).as(String.valueOf(start.body())).isEqualTo(200);
        String name = start.body().get("name").asString();
        waitFor(id, Set.of("FAILED"));

        // Sam started it and watches it: one message, not two.
        JsonNode mine = awaitMessages(sam, 1);
        JsonNode m = mine.get(0);
        assertThat(m.get("type").asString()).isEqualTo("RUN_FAILED");
        assertThat(m.get("level").asString()).isEqualTo("ERROR");
        assertThat(m.get("title").asString()).isEqualTo(name + " failed");
        assertThat(m.get("message").asString()).startsWith("Run 1: ");
        assertThat(m.get("migrationId").asLong()).isEqualTo(id);
        assertThat(m.get("run").asInt()).isEqualTo(1);
        assertThat(m.get("read").asBoolean()).isFalse();
        JsonNode summary = api.call(HttpMethod.GET, "/api/notifications/summary", null, sam)
                .body();
        assertThat(summary.get("unread").asLong()).isEqualTo(1);
        assertThat(summary.get("latestId").asLong()).isEqualTo(m.get("id").asLong());
        assertThat(awaitMessages(wendy, 1).get(0).get("title").asString()).isEqualTo(name + " failed");
        assertThat(messages(admin).size()).isZero(); // created it, but neither started nor watches it

        // Only the webhook that subscribes to failures gets it.
        assertThat(dispatcher.tick()).isEqualTo(1);
        assertThat(RECEIVER.received(completions)).isEmpty();
        List<WebhookReceiver.Request> got = RECEIVER.received(failures);
        assertThat(got).hasSize(1);
        WebhookReceiver.Request request = got.getFirst();
        assertThat(request.header("Content-Type")).startsWith("application/json");
        assertThat(request.header("User-Agent")).isEqualTo("DataMine-Webhook/1.1");
        assertThat(request.header("X-DataMine-Event")).isEqualTo("run.failed");
        String timestamp = request.header("X-DataMine-Timestamp");
        assertThat(Long.parseLong(timestamp))
                .isCloseTo(clock.instant().getEpochSecond(), org.assertj.core.data.Offset.offset(60L));
        assertThat(request.header("X-DataMine-Signature")).isEqualTo(sign(secret, timestamp, request.body()));
        JsonNode event = JSON.readTree(request.body());
        assertThat(event.get("type").asString()).isEqualTo("run.failed");
        assertThat(event.get("id").asString()).isEqualTo(request.header("X-DataMine-Event-Id"));
        assertThat(event.get("link").asString()).isEqualTo("https://datamine.example.com/migrations/" + id);
        assertThat(event.get("migration").get("name").asString()).isEqualTo(name);
        assertThat(event.get("migration").get("source").asString()).isEqualTo("Down PG · public");
        assertThat(event.get("run").get("number").asInt()).isEqualTo(1);
        assertThat(event.get("run").get("status").asString()).isEqualTo("FAILED");
        assertThat(event.get("run").get("startedBy").asString()).isEqualTo("sam");
        assertThat(event.get("run").get("trigger").asString()).isEqualTo("MANUAL");

        JsonNode log = deliveries(webhookId, null);
        assertThat(log.size()).isEqualTo(1);
        assertThat(log.get(0).get("status").asString()).isEqualTo("DELIVERED");
        assertThat(log.get(0).get("attempts").asInt()).isEqualTo(1);
        assertThat(log.get(0).get("responseStatus").asInt()).isEqualTo(200);
        assertThat(log.get(0).get("eventCode").asString()).isEqualTo("run.failed");
        assertThat(log.get(0).get("title").asString()).isEqualTo(name + " failed");
        assertThat(String.valueOf(log.get(0).get("id").asLong())).isEqualTo(request.header("X-DataMine-Delivery"));
        JsonNode hook = webhook(webhookId);
        assertThat(hook.get("lastDeliveryStatus").asString()).isEqualTo("DELIVERED");
        assertThat(hook.get("openDeliveries").asLong()).isZero();
        assertThat(dispatcher.tick()).isZero();

        // Unwatching stops the messages; deleting the migration forgets its watchers.
        Response off = api.call(HttpMethod.DELETE, watch, null, wendy);
        assertThat(off.body().get("watching").asBoolean()).isFalse();
        assertThat(off.body().get("watchers").asInt()).isEqualTo(1);
        assertThat(api.call(HttpMethod.DELETE, "/api/migrations/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(watches.countByMigrationId(id)).isZero();
    }

    @Test
    void messagesAreReadAndRemovedByTheirOwnerOnly() {
        Instant now = Instant.now();
        Notification first = notifications.save(
                new Notification("nina", EventType.RUN_COMPLETED, "A completed", "Run 1 wrote 5 rows.", 1L, 1, now));
        Notification second = notifications.save(
                new Notification("nina", EventType.RUN_FAILED, "B failed", "Run 2: boom", 2L, 2, now));
        Notification third = notifications.save(
                new Notification("nina", EventType.SCHEDULE_SKIPPED, "C: skipped", "Still going", 3L, null, now));
        notifications.save(new Notification("omar", EventType.RUN_FAILED, "D failed", "x", 4L, 1, now));
        String nina = ApiClient.token("nina");
        String omar = ApiClient.token("omar");

        JsonNode list = page("/api/notifications", nina);
        assertThat(list.size()).isEqualTo(3);
        assertThat(list.get(0).get("id").asLong()).isEqualTo(third.getId()); // newest first
        assertThat(list.get(0).get("level").asString()).isEqualTo("WARNING");
        assertThat(list.get(0).get("run").isNull()).isTrue();

        Response read = api.call(HttpMethod.POST, "/api/notifications/" + second.getId() + "/read", null, nina);
        assertThat(read.status()).isEqualTo(200);
        assertThat(read.body().get("read").asBoolean()).isTrue();
        assertThat(page("/api/notifications?unread=true", nina).size()).isEqualTo(2);
        assertThat(api.call(HttpMethod.GET, "/api/notifications/summary", null, nina)
                        .body()
                        .get("unread")
                        .asLong())
                .isEqualTo(2);

        // Omar cannot see, read or remove Nina's.
        assertThat(page("/api/notifications", omar).size()).isEqualTo(1);
        assertThat(api.call(HttpMethod.POST, "/api/notifications/" + first.getId() + "/read", null, omar)
                        .status())
                .isEqualTo(404);
        assertThat(api.call(HttpMethod.DELETE, "/api/notifications/" + first.getId(), null, omar)
                        .status())
                .isEqualTo(404);

        Response all = api.call(HttpMethod.POST, "/api/notifications/read-all", null, nina);
        assertThat(all.body().get("read").asInt()).isEqualTo(2);
        JsonNode summary = api.call(HttpMethod.GET, "/api/notifications/summary", null, nina)
                .body();
        assertThat(summary.get("unread").asLong()).isZero();
        assertThat(summary.get("latestId").asLong()).isEqualTo(third.getId());
        assertThat(api.call(HttpMethod.GET, "/api/notifications/summary", null, omar)
                        .body()
                        .get("unread")
                        .asLong())
                .isEqualTo(1);

        assertThat(api.call(HttpMethod.DELETE, "/api/notifications/" + first.getId(), null, nina)
                        .status())
                .isEqualTo(204);
        assertThat(page("/api/notifications", nina).size()).isEqualTo(2);
        assertThat(api.call(HttpMethod.GET, "/api/notifications", null, null).status())
                .isEqualTo(401);
        assertThat(api.call(
                                HttpMethod.GET,
                                "/api/notifications/summary",
                                null,
                                ApiClient.runAsToken("nina", List.of(), "x"))
                        .status())
                .isEqualTo(401);
    }

    @Test
    void webhooksNeedIntegrationManage() {
        String operator = ApiClient.token(
                "operator",
                Permission.MIGRATION_READ,
                Permission.MIGRATION_RUN,
                Permission.CONNECTION_USE,
                Permission.USER_MANAGE,
                Permission.SYSTEM_MONITOR);
        Map<String, Object> body =
                Map.of("name", "x", "kind", "JSON", "url", RECEIVER.url("/x"), "events", List.of("RUN_FAILED"));
        assertThat(api.call(HttpMethod.GET, "/api/integrations/webhooks", null, operator)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.POST, "/api/integrations/webhooks", body, operator)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/integrations/events", null, operator)
                        .status())
                .isEqualTo(403);
        assertThat(api.call(HttpMethod.GET, "/api/integrations/webhooks", null, null)
                        .status())
                .isEqualTo(401);

        String integrator = ApiClient.token("ivy", Permission.INTEGRATION_MANAGE);
        assertThat(api.call(HttpMethod.GET, "/api/integrations/webhooks", null, integrator)
                        .status())
                .isEqualTo(200);
        JsonNode events = api.call(HttpMethod.GET, "/api/integrations/events", null, integrator)
                .body();
        assertThat(events.size()).isEqualTo(7);
        assertThat(events.get(0).get("type").asString()).isEqualTo("RUN_COMPLETED");
        assertThat(events.get(0).get("code").asString()).isEqualTo("run.completed");
        assertThat(events.get(0).get("label").asString()).isEqualTo("Run completed");
        events.forEach(e -> assertThat(e.get("type").asString()).isNotIn("WEBHOOK_TEST", "WEBHOOK_PAUSED"));
    }

    @Test
    void addressesAreCheckedStoredEncryptedAndNeverShownAgain() {
        Response metadata = api.call(
                HttpMethod.POST,
                "/api/integrations/webhooks",
                hook("Cloud metadata", "JSON", "http://169.254.169.254/latest/meta-data/", List.of("RUN_FAILED")),
                admin);
        assertThat(metadata.status()).isEqualTo(400);
        assertThat(metadata.error("url")).contains("169.254.169.254").contains("private or local network");
        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/integrations/webhooks",
                                hook("Private", "JSON", "http://10.0.0.8/hook", List.of("RUN_FAILED")),
                                admin)
                        .error("url"))
                .contains("private or local network");
        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/integrations/webhooks",
                                hook("FTP", "JSON", "ftp://127.0.0.1/x", List.of("RUN_FAILED")),
                                admin)
                        .error("url"))
                .startsWith("Use an address that starts with https://");
        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/integrations/webhooks",
                                hook("Basic auth", "JSON", "https://me:pw@127.0.0.1/x", List.of("RUN_FAILED")),
                                admin)
                        .error("url"))
                .isEqualTo("Leave the user name and password out of the address");
        Response empty = api.call(
                HttpMethod.POST, "/api/integrations/webhooks", Map.of("name", " ", "events", List.of()), admin);
        assertThat(empty.status()).isEqualTo(400);
        assertThat(empty.error("name")).isEqualTo("Enter a name");
        assertThat(empty.error("kind")).isEqualTo("Choose Slack, Microsoft Teams or JSON");
        assertThat(empty.error("url")).isEqualTo("Enter the address to send to");
        assertThat(empty.error("events")).isEqualTo("Choose at least one event");
        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/integrations/webhooks",
                                hook("Tests", "JSON", RECEIVER.url("/t"), List.of("WEBHOOK_TEST")),
                                admin)
                        .error("events"))
                .isEqualTo("WEBHOOK_TEST cannot be chosen");

        String path = "/services/T000/B000/" + UUID.randomUUID().toString().replace("-", "");
        JsonNode created = createWebhook("Team chat", "SLACK", RECEIVER.url(path), List.of("RUN_FAILED"));
        JsonNode hook = created.get("webhook");
        long id = hook.get("id").asLong();
        assertThat(hook.get("urlHint").asString()).isEqualTo(RECEIVER.url("/…" + path.substring(path.length() - 4)));
        assertThat(hook.has("url")).isFalse();
        assertThat(hook.has("secret")).isFalse();
        assertThat(hook.get("enabled").asBoolean()).isTrue();
        assertThat(hook.get("createdBy").asString()).isEqualTo("admin");
        assertThat(created.get("secret").asString()).startsWith("whsec_").hasSize(49);
        Webhook stored = webhooks.findById(id).orElseThrow();
        assertThat(stored.getUrl())
                .startsWith("v2:" + cipher.keyId() + ":")
                .doesNotContain("127.0.0.1")
                .doesNotContain(path);
        assertThat(stored.getSecret())
                .startsWith("v2:" + cipher.keyId() + ":")
                .isNotEqualTo(created.get("secret").asString());

        assertThat(api.call(
                                HttpMethod.POST,
                                "/api/integrations/webhooks",
                                hook("TEAM CHAT", "JSON", RECEIVER.url("/y"), List.of("RUN_FAILED")),
                                admin)
                        .error("name"))
                .isEqualTo("Another webhook has this name");

        JsonNode listed = api.call(HttpMethod.GET, "/api/integrations/webhooks", null, admin)
                .body();
        assertThat(listed.size()).isEqualTo(1);
        assertThat(listed.get(0).has("url")).isFalse();

        // A blank address keeps the saved one.
        Response renamed = api.call(
                HttpMethod.PUT,
                "/api/integrations/webhooks/" + id,
                Map.of(
                        "name",
                        "Team chat (ops)",
                        "kind",
                        "SLACK",
                        "url",
                        "",
                        "events",
                        List.of("RUN_FAILED", "SCHEDULE_PAUSED")),
                admin);
        assertThat(renamed.status()).as(String.valueOf(renamed.body())).isEqualTo(200);
        assertThat(renamed.body().get("urlHint").asString())
                .isEqualTo(hook.get("urlHint").asString());
        assertThat(renamed.body().get("events").size()).isEqualTo(2);
        assertThat(webhooks.findById(id).orElseThrow().getUrl()).isEqualTo(stored.getUrl());
        assertThat(api.call(
                                HttpMethod.PUT,
                                "/api/integrations/webhooks/" + id,
                                hook("Team chat (ops)", "SLACK", "http://192.168.0.10/x", List.of("RUN_FAILED")),
                                admin)
                        .error("url"))
                .contains("private or local network");

        assertThat(api.call(HttpMethod.DELETE, "/api/integrations/webhooks/" + id, null, admin)
                        .status())
                .isEqualTo(204);
        assertThat(api.call(HttpMethod.GET, "/api/integrations/webhooks/" + id, null, admin)
                        .status())
                .isEqualTo(404);
    }

    @Test
    void theTestButtonSendsASignedMessageAndShowsTheAnswer() throws Exception {
        String path = "/hooks/" + UUID.randomUUID();
        JsonNode created = createWebhook("Slack test", "SLACK", RECEIVER.url(path), List.of("RUN_FAILED"));
        long id = created.get("webhook").get("id").asLong();
        String secret = created.get("secret").asString();
        // switched off: the test button still sends
        api.call(
                HttpMethod.PUT,
                "/api/integrations/webhooks/" + id,
                Map.of("name", "Slack test", "kind", "SLACK", "events", List.of("RUN_FAILED"), "enabled", false),
                admin);

        Response ok = api.call(HttpMethod.POST, "/api/integrations/webhooks/" + id + "/test", null, admin);
        assertThat(ok.status()).as(String.valueOf(ok.body())).isEqualTo(200);
        assertThat(ok.body().get("ok").asBoolean()).isTrue();
        assertThat(ok.body().get("responseStatus").asInt()).isEqualTo(200);
        assertThat(ok.body().get("delivery").get("eventType").asString()).isEqualTo("WEBHOOK_TEST");
        assertThat(ok.body().get("delivery").get("status").asString()).isEqualTo("DELIVERED");
        WebhookReceiver.Request request = RECEIVER.received(path).getFirst();
        assertThat(request.header("X-DataMine-Event")).isEqualTo("webhook.test");
        assertThat(request.header("X-DataMine-Signature"))
                .isEqualTo(sign(secret, request.header("X-DataMine-Timestamp"), request.body()));
        JsonNode slack = JSON.readTree(request.body());
        assertThat(slack.get("text").asString()).startsWith("Test message from DataMine: Sent by admin");
        assertThat(slack.get("blocks").get(0).get("text").get("text").asString())
                .contains("<https://datamine.example.com/admin/integrations|Test message from DataMine>");

        RECEIVER.answer(path, 500);
        Response bad = api.call(HttpMethod.POST, "/api/integrations/webhooks/" + id + "/test", null, admin);
        assertThat(bad.body().get("ok").asBoolean()).isFalse();
        assertThat(bad.body().get("responseStatus").asInt()).isEqualTo(500);
        assertThat(bad.body().get("error").asString()).isEqualTo("HTTP 500: receiver says no (500)");
        assertThat(bad.body().get("delivery").get("status").asString()).isEqualTo("FAILED"); // tests are not retried
        JsonNode hook = webhook(id);
        assertThat(hook.get("failuresInRow").asInt()).isZero(); // tests do not count
        assertThat(hook.get("lastDeliveryStatus").isNull()).isTrue();
        assertThat(dispatcher.tick()).isZero();

        // A new secret signs from now on; the old one no longer matches.
        String fresh = api.call(HttpMethod.POST, "/api/integrations/webhooks/" + id + "/secret", null, admin)
                .body()
                .get("secret")
                .asString();
        assertThat(fresh).startsWith("whsec_").isNotEqualTo(secret);
        api.call(HttpMethod.POST, "/api/integrations/webhooks/" + id + "/test", null, admin);
        WebhookReceiver.Request last = RECEIVER.received(path).getLast();
        String ts = last.header("X-DataMine-Timestamp");
        assertThat(last.header("X-DataMine-Signature")).isEqualTo(sign(fresh, ts, last.body()));
        assertThat(last.header("X-DataMine-Signature")).isNotEqualTo(sign(secret, ts, last.body()));
        assertThat(deliveries(id, null).size()).isEqualTo(3);
        assertThat(deliveries(id, "FAILED").size()).isEqualTo(1);
    }

    @Test
    void failedDeliveriesAreRetriedThenTheWebhookSwitchesItselfOff() {
        String path = "/hooks/" + UUID.randomUUID();
        long id = createWebhook("Flaky", "JSON", RECEIVER.url(path), List.of("RUN_FAILED"))
                .get("webhook")
                .get("id")
                .asLong();

        // Three attempts (the first and two retries, 15 s and 1 min later), all refused with 503.
        RECEIVER.answer(path, 503, 503, 503);
        long first = delivery(id, "First").getId();
        assertThat(dispatcher.tick()).isEqualTo(1);
        WebhookDelivery d = deliveries.findById(first).orElseThrow();
        assertThat(d.getStatus().name()).isEqualTo("RETRYING");
        assertThat(d.getNextAttemptAt()).isEqualTo(d.getLastAttemptAt().plusSeconds(15));
        assertThat(dispatcher.tick()).isZero(); // not due yet
        clock.moveBy(Duration.ofSeconds(16));
        assertThat(dispatcher.tick()).isEqualTo(1);
        d = deliveries.findById(first).orElseThrow();
        assertThat(d.getNextAttemptAt()).isEqualTo(d.getLastAttemptAt().plusSeconds(60));
        clock.moveBy(Duration.ofSeconds(61));
        assertThat(dispatcher.tick()).isEqualTo(1);
        d = deliveries.findById(first).orElseThrow();
        assertThat(d.getStatus().name()).isEqualTo("FAILED");
        assertThat(d.getAttempts()).isEqualTo(3);
        assertThat(d.getResponseStatus()).isEqualTo(503);
        assertThat(d.getError()).isEqualTo("HTTP 503: receiver says no (503)");
        JsonNode hook = webhook(id);
        assertThat(hook.get("enabled").asBoolean()).isTrue();
        assertThat(hook.get("failuresInRow").asInt()).isEqualTo(1);
        assertThat(hook.get("lastDeliveryStatus").asString()).isEqualTo("FAILED");

        // 429 with Retry-After: waits as asked (up to the longest wait), then a 404 is final.
        RECEIVER.answerWithRetryAfter(path, 429, "30");
        RECEIVER.answer(path, 404);
        long second = delivery(id, "Second").getId();
        assertThat(dispatcher.tick()).isEqualTo(1);
        d = deliveries.findById(second).orElseThrow();
        assertThat(d.getStatus().name()).isEqualTo("RETRYING");
        assertThat(d.getNextAttemptAt()).isEqualTo(d.getLastAttemptAt().plusSeconds(30));
        clock.moveBy(Duration.ofSeconds(31));
        assertThat(dispatcher.tick()).isEqualTo(1);
        d = deliveries.findById(second).orElseThrow();
        assertThat(d.getStatus().name()).isEqualTo("FAILED");
        assertThat(d.getAttempts()).isEqualTo(2);

        // Two failed deliveries in a row: switched off, and whoever saved it is told.
        hook = webhook(id);
        assertThat(hook.get("enabled").asBoolean()).isFalse();
        assertThat(hook.get("pausedReason").asString())
                .startsWith("2 deliveries in a row failed, so DataMine switched this webhook off")
                .endsWith("HTTP 404: receiver says no (404)");
        JsonNode told = messages(admin);
        assertThat(told.size()).isEqualTo(1);
        assertThat(told.get(0).get("type").asString()).isEqualTo("WEBHOOK_PAUSED");
        assertThat(told.get(0).get("title").asString()).isEqualTo("Webhook Flaky switched off");

        // Left waiting while it is off: given up without being sent.
        int before = RECEIVER.received(path).size();
        long third = delivery(id, "Third").getId();
        assertThat(dispatcher.tick()).isEqualTo(1);
        d = deliveries.findById(third).orElseThrow();
        assertThat(d.getStatus().name()).isEqualTo("FAILED");
        assertThat(d.getAttempts()).isZero();
        assertThat(d.getError()).isEqualTo("The webhook is switched off");
        assertThat(RECEIVER.received(path)).hasSize(before);

        String resend = "/api/integrations/webhooks/" + id + "/deliveries/" + first + "/resend";
        Response off = api.call(HttpMethod.POST, resend, null, admin);
        assertThat(off.status()).isEqualTo(409);
        assertThat(off.detail()).isEqualTo("Switch the webhook on first: it is off");

        // Switched on again: the pause is cleared, and a resend goes out with the same event id.
        Response on = api.call(
                HttpMethod.PUT,
                "/api/integrations/webhooks/" + id,
                Map.of("name", "Flaky", "kind", "JSON", "events", List.of("RUN_FAILED"), "enabled", true),
                admin);
        assertThat(on.body().get("enabled").asBoolean()).isTrue();
        assertThat(on.body().get("pausedReason").isNull()).isTrue();
        assertThat(on.body().get("failuresInRow").asInt()).isZero();
        Response again = api.call(HttpMethod.POST, resend, null, admin);
        assertThat(again.status()).as(String.valueOf(again.body())).isEqualTo(202);
        assertThat(again.body().get("status").asString()).isEqualTo("PENDING");
        assertThat(again.body().get("eventId").asString()).isEqualTo(d(first).getEventId());
        Response busy = api.call(
                HttpMethod.POST,
                "/api/integrations/webhooks/" + id + "/deliveries/"
                        + again.body().get("id").asLong() + "/resend",
                null,
                admin);
        assertThat(busy.status()).isEqualTo(409);
        assertThat(dispatcher.tick()).isEqualTo(1);
        assertThat(RECEIVER.received(path).getLast().header("X-DataMine-Event-Id"))
                .isEqualTo(d(first).getEventId());
        assertThat(webhook(id).get("lastDeliveryStatus").asString()).isEqualTo("DELIVERED");
        assertThat(deliveries(id, "DELIVERED").size()).isEqualTo(1);
    }

    @Test
    void aScheduleSwitchedOffReachesItsOwnerWatchersAndWebhooks() {
        long id = migration("Nightly");
        String bob =
                ApiClient.token("bob", Permission.MIGRATION_READ, Permission.MIGRATION_RUN, Permission.CONNECTION_USE);
        String wally = ApiClient.token("wally", Permission.MIGRATION_READ);
        api.call(HttpMethod.PUT, "/api/migrations/" + id + "/watch", null, wally);
        String path = "/hooks/" + UUID.randomUUID();
        createWebhook("Schedules", "TEAMS", RECEIVER.url(path), List.of("SCHEDULE_PAUSED", "SCHEDULE_NOT_STARTED"));
        Response saved = api.call(
                HttpMethod.PUT,
                "/api/migrations/" + id + "/schedule",
                Map.of("kind", "HOURLY", "timeZone", "UTC"),
                bob);
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        Instant due = Instant.parse(saved.body().get("nextRunAt").asString());
        FAKE.failRunAs("bob", 409);
        try {
            clock.moveTo(due.plusSeconds(1));
            assertThat(runner.tick()).isEqualTo(1);
        } finally {
            FAKE.recoverRunAs("bob");
        }
        String name = detail(id, admin).get("name").asString();
        JsonNode bobs = messages(bob);
        assertThat(bobs.size()).isEqualTo(1);
        assertThat(bobs.get(0).get("type").asString()).isEqualTo("SCHEDULE_PAUSED");
        assertThat(bobs.get(0).get("title").asString()).isEqualTo(name + ": schedule switched off");
        assertThat(bobs.get(0).get("message").asString()).startsWith("Fake run-as failure 409 for bob.");
        assertThat(messages(wally).size()).isEqualTo(1);

        assertThat(dispatcher.tick()).isEqualTo(1);
        WebhookReceiver.Request request = RECEIVER.received(path).getFirst();
        assertThat(request.header("X-DataMine-Event")).isEqualTo("schedule.paused");
        JsonNode card = JSON.readTree(request.body()).get("attachments").get(0).get("content");
        assertThat(card.get("body").get(0).get("text").asString()).isEqualTo(name + ": schedule switched off");
        JsonNode facts = card.get("body").get(2).get("facts");
        assertThat(facts.get(0).get("value").asString()).isEqualTo("Every hour at :00, UTC time");
        assertThat(facts.get(1).get("value").asString()).isEqualTo("bob");
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> hook(String name, String kind, String url, List<String> events) {
        return Map.of("name", name, "kind", kind, "url", url, "events", events);
    }

    private JsonNode createWebhook(String name, String kind, String url, List<String> events) {
        Response r = api.call(HttpMethod.POST, "/api/integrations/webhooks", hook(name, kind, url, events), admin);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r.body();
    }

    private JsonNode webhook(long id) {
        Response r = api.call(HttpMethod.GET, "/api/integrations/webhooks/" + id, null, admin);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private JsonNode deliveries(long webhookId, String status) {
        return page(
                "/api/integrations/webhooks/" + webhookId + "/deliveries" + (status == null ? "" : "?status=" + status),
                admin);
    }

    /** An event for one webhook, as the notifier would leave it. */
    private WebhookDelivery delivery(long webhookId, String title) {
        String eventId = UUID.randomUUID().toString();
        String json = "{\"id\":\"" + eventId + "\",\"type\":\"run.failed\",\"title\":\"" + title + "\"}";
        return deliveries.save(new WebhookDelivery(webhookId, eventId, EventType.RUN_FAILED, json, clock.instant()));
    }

    private WebhookDelivery d(long id) {
        return deliveries.findById(id).orElseThrow();
    }

    private JsonNode page(String path, String token) {
        Response r = api.call(HttpMethod.GET, path, null, token);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        return r.body().get("content");
    }

    private JsonNode messages(String token) {
        return page("/api/notifications", token);
    }

    /** Messages are written just after the run's status: wait for them. */
    private JsonNode awaitMessages(String token, int count) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        JsonNode list = messages(token);
        while (list.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
            list = messages(token);
        }
        assertThat(list.size()).isEqualTo(count);
        return list;
    }

    private JsonNode detail(long id, String token) {
        Response r = api.call(HttpMethod.GET, "/api/migrations/" + id, null, token);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private void waitFor(long id, Set<String> statuses) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        JsonNode m = detail(id, admin);
        while (!statuses.contains(m.get("status").asString()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
            m = detail(id, admin);
        }
        assertThat(m.get("status").asString()).isIn(statuses);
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

    private static String sign(String secret, String timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256="
                + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }
}
