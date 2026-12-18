package com.datamine.migration.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.WebhookKind;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

/** DataMine's JSON for an event, the Slack and Teams messages made from it, and the signature. */
class WebhookPayloadsTest {

    private final WebhookPayloads payloads = new WebhookPayloads();
    private final JsonMapper json = JsonMapper.builder().build();

    private static NotifyEvent failedRun() {
        return new NotifyEvent(
                "6f1c2a8e-0000-4000-8000-000000000001",
                EventType.RUN_FAILED,
                Instant.parse("2026-12-01T02:00:07Z"),
                "Orders <nightly> failed",
                "Run 12: Table orders: duplicate key & more",
                "/migrations/42",
                new NotifyEvent.MigrationFacts(42L, "Orders <nightly>", "Sales PG · public", "Warehouse · dbo"),
                new NotifyEvent.RunFacts(
                        12,
                        RunTrigger.SCHEDULE,
                        "maya",
                        "FAILED",
                        Instant.parse("2026-12-01T02:00:00Z"),
                        Instant.parse("2026-12-01T02:00:07Z"),
                        7_400L,
                        125_000,
                        123_456,
                        100_000,
                        23_456,
                        0,
                        3,
                        2,
                        0),
                null);
    }

    @Test
    void theEventJsonHasEveryFactAndAFullLink() {
        JsonNode e = json.readTree(payloads.event(failedRun(), "https://datamine.example.com"));
        assertThat(e.get("id").asString()).isEqualTo("6f1c2a8e-0000-4000-8000-000000000001");
        assertThat(e.get("type").asString()).isEqualTo("run.failed");
        assertThat(e.get("level").asString()).isEqualTo("ERROR");
        assertThat(e.get("occurredAt").asString()).isEqualTo("2026-12-01T02:00:07Z");
        assertThat(e.get("link").asString()).isEqualTo("https://datamine.example.com/migrations/42");
        assertThat(e.get("migration").get("name").asString()).isEqualTo("Orders <nightly>");
        assertThat(e.get("migration").get("target").asString()).isEqualTo("Warehouse · dbo");
        JsonNode run = e.get("run");
        assertThat(run.get("number").asInt()).isEqualTo(12);
        assertThat(run.get("trigger").asString()).isEqualTo("SCHEDULE");
        assertThat(run.get("rowsWritten").asLong()).isEqualTo(123_456);
        assertThat(run.get("durationMs").asLong()).isEqualTo(7_400);
        assertThat(e.get("schedule").isNull()).isTrue();
    }

    @Test
    void slackGetsTextAndBlocksWithEscapedText() {
        String event = payloads.event(failedRun(), "https://datamine.example.com");
        JsonNode slack = json.readTree(payloads.body(WebhookKind.SLACK, event));
        assertThat(slack.get("text").asString())
                .isEqualTo("Orders &lt;nightly&gt; failed: Run 12: Table orders: duplicate key &amp; more");
        String section = slack.get("blocks").get(0).get("text").get("text").asString();
        assertThat(section)
                .startsWith(":red_circle: *<https://datamine.example.com/migrations/42|Orders &lt;nightly&gt; failed>*")
                .endsWith("\nRun 12: Table orders: duplicate key &amp; more");
        assertThat(slack.get("blocks").get(1).get("elements").get(0).get("text").asString())
                .isEqualTo("DataMine · run 12 · started by its schedule, as maya · 123,456 rows written · 7.4 s");
    }

    @Test
    void teamsGetsAnAdaptiveCardWithAButton() {
        String event = payloads.event(failedRun(), "https://datamine.example.com");
        JsonNode teams = json.readTree(payloads.body(WebhookKind.TEAMS, event));
        assertThat(teams.get("type").asString()).isEqualTo("message");
        JsonNode attachment = teams.get("attachments").get(0);
        assertThat(attachment.get("contentType").asString()).isEqualTo("application/vnd.microsoft.card.adaptive");
        JsonNode card = attachment.get("content");
        assertThat(card.get("type").asString()).isEqualTo("AdaptiveCard");
        assertThat(card.get("version").asString()).isEqualTo("1.4");
        assertThat(card.get("body").get(0).get("text").asString()).isEqualTo("Orders <nightly> failed");
        assertThat(card.get("body").get(0).get("color").asString()).isEqualTo("Attention");
        assertThat(card.get("body").get(2).get("type").asString()).isEqualTo("FactSet");
        assertThat(card.get("actions").get(0).get("type").asString()).isEqualTo("Action.OpenUrl");
        assertThat(card.get("actions").get(0).get("url").asString())
                .isEqualTo("https://datamine.example.com/migrations/42");
    }

    @Test
    void jsonWebhooksGetTheEventAsItIs() {
        String event = payloads.event(failedRun(), "https://datamine.example.com");
        assertThat(payloads.body(WebhookKind.JSON, event)).isEqualTo(event);
    }

    @Test
    void scheduleEventsCarryTheSchedule() {
        NotifyEvent paused = new NotifyEvent(
                "id-2",
                EventType.SCHEDULE_PAUSED,
                Instant.parse("2026-12-01T02:00:00Z"),
                "Orders: schedule switched off",
                "bob can no longer run it.",
                "/migrations/42",
                new NotifyEvent.MigrationFacts(42L, "Orders", "A · public", "B · public"),
                null,
                new NotifyEvent.ScheduleFacts(
                        "Every day at 02:00 (UTC)", "bob", Instant.parse("2026-12-01T02:00:00Z")));
        String event = payloads.event(paused, "http://localhost:4200");
        JsonNode e = json.readTree(event);
        assertThat(e.get("run").isNull()).isTrue();
        assertThat(e.get("schedule").get("owner").asString()).isEqualTo("bob");
        assertThat(e.get("schedule").get("dueAt").asString()).isEqualTo("2026-12-01T02:00:00Z");
        JsonNode slack = json.readTree(payloads.body(WebhookKind.SLACK, event));
        assertThat(slack.get("blocks").get(1).get("elements").get(0).get("text").asString())
                .isEqualTo("DataMine · Every day at 02:00 (UTC) · owner bob");
        JsonNode teams = json.readTree(payloads.body(WebhookKind.TEAMS, event));
        assertThat(teams.get("attachments")
                        .get(0)
                        .get("content")
                        .get("body")
                        .get(2)
                        .get("facts")
                        .size())
                .isEqualTo(2);
    }

    @Test
    void theSignatureIsHmacSha256OfTimestampDotBody() {
        // Reference values from Python's hmac module.
        assertThat(WebhookPayloads.signature("whsec_test", 1_700_000_000L, "{\"a\":1}"))
                .isEqualTo("sha256=38877139021993b830af32feea6e18a8da83eb2f6e49ee50bd9e4cf4ca4d3789");
        assertThat(WebhookPayloads.signature("whsec_test", 1_700_000_000L, "{\"title\":\"Café ✓\"}"))
                .isEqualTo("sha256=98bcfdcc010a0d0eda3174852cfe1321c606bdd79dd347cdcdd778216c33cc12");
    }

    @Test
    void durationsAndCountsReadWell() {
        assertThat(WebhookPayloads.took(400)).isEqualTo("0.4 s");
        assertThat(WebhookPayloads.took(59_949)).isEqualTo("59.9 s");
        assertThat(WebhookPayloads.took(245_000)).isEqualTo("4 min 05 s");
        assertThat(WebhookPayloads.took(7_380_000)).isEqualTo("2 h 03 min");
        assertThat(WebhookPayloads.grouped(1_234_567)).isEqualTo("1,234,567");
    }
}
