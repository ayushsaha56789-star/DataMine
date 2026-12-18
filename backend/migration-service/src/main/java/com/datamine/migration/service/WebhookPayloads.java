package com.datamine.migration.service;

import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.NotificationLevel;
import com.datamine.migration.domain.WebhookKind;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The bodies DataMine sends. Every event is first written as DataMine's JSON (kept with each delivery); a Slack
 * message (text with blocks) or a Teams message (an Adaptive Card) is made from that JSON at each attempt.
 */
@Component
public class WebhookPayloads {

    private final JsonMapper mapper = JsonMapper.builder().build();

    /** DataMine's JSON for an event, with full links under {@code base} (the UI's address). */
    public String event(NotifyEvent e, String base) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", e.id());
        json.put("type", e.type().code());
        json.put("occurredAt", e.at().toString());
        json.put("level", e.type().level().name());
        json.put("title", e.title());
        json.put("message", e.message());
        json.put("link", e.path() == null ? base : base + e.path());
        json.put("migration", null);
        json.put("run", null);
        json.put("schedule", null);
        if (e.migration() != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.migration().id());
            m.put("name", e.migration().name());
            m.put("source", e.migration().source());
            m.put("target", e.migration().target());
            json.put("migration", m);
        }
        if (e.run() != null) {
            NotifyEvent.RunFacts r = e.run();
            Map<String, Object> run = new LinkedHashMap<>();
            run.put("number", r.number());
            run.put("trigger", r.trigger().name());
            run.put("startedBy", r.startedBy());
            run.put("status", r.status());
            run.put("startedAt", r.startedAt() == null ? null : r.startedAt().toString());
            run.put("endedAt", r.endedAt() == null ? null : r.endedAt().toString());
            run.put("durationMs", r.durationMs());
            run.put("rowsRead", r.rowsRead());
            run.put("rowsWritten", r.rowsWritten());
            run.put("rowsInserted", r.rowsInserted());
            run.put("rowsUpdated", r.rowsUpdated());
            run.put("rowsSkipped", r.rowsSkipped());
            run.put("tables", r.tables());
            run.put("tablesCompleted", r.tablesCompleted());
            run.put("warnings", r.warnings());
            json.put("run", run);
        }
        if (e.schedule() != null) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("description", e.schedule().description());
            s.put("owner", e.schedule().owner());
            s.put(
                    "dueAt",
                    e.schedule().dueAt() == null ? null : e.schedule().dueAt().toString());
            json.put("schedule", s);
        }
        return mapper.writeValueAsString(json);
    }

    /** The body for a webhook of this kind, made from DataMine's JSON. */
    public String body(WebhookKind kind, String eventJson) {
        return switch (kind) {
            case JSON -> eventJson;
            case SLACK -> slack(mapper.readTree(eventJson));
            case TEAMS -> teams(mapper.readTree(eventJson));
        };
    }

    /** {@code sha256=} and the hex HMAC-SHA256 of {@code timestamp + "." + body}, keyed with the secret. */
    public static String signature(String secret, long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }

    // ------------------------------------------------------------------ Slack

    private String slack(JsonNode e) {
        String title = text(e, "title");
        String message = text(e, "message");
        String link = text(e, "link");
        String icon = switch (level(e)) {
            case SUCCESS -> ":white_check_mark:";
            case WARNING -> ":warning:";
            case ERROR -> ":red_circle:";
            case INFO -> ":information_source:";
        };
        String headline = icon + " *<" + slackEscape(link) + "|" + slackEscape(title) + ">*";
        Map<String, Object> section = Map.of(
                "type",
                "section",
                "text",
                Map.of("type", "mrkdwn", "text", headline + (message == null ? "" : "\n" + slackEscape(message))));
        List<Object> blocks = new ArrayList<>();
        blocks.add(section);
        String facts = String.join(" · ", facts(e));
        if (!facts.isEmpty()) {
            blocks.add(Map.of(
                    "type",
                    "context",
                    "elements",
                    List.of(Map.of("type", "mrkdwn", "text", slackEscape("DataMine · " + facts)))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        // the notification's text; Slack reads <...> here too, so a name like <!channel> must not ping anyone
        body.put("text", slackEscape(title + (message == null ? "" : ": " + message)));
        body.put("blocks", blocks);
        return mapper.writeValueAsString(body);
    }

    private static String slackEscape(String text) {
        return text == null
                ? ""
                : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------ Teams

    private String teams(JsonNode e) {
        String color = switch (level(e)) {
            case SUCCESS -> "Good";
            case WARNING -> "Warning";
            case ERROR -> "Attention";
            case INFO -> "Accent";
        };
        List<Object> body = new ArrayList<>();
        body.add(Map.of(
                "type",
                "TextBlock",
                "size",
                "Medium",
                "weight",
                "Bolder",
                "color",
                color,
                "wrap",
                true,
                "text",
                nn(text(e, "title"))));
        String message = text(e, "message");
        if (message != null) body.add(Map.of("type", "TextBlock", "wrap", true, "text", message));
        List<Map<String, String>> facts = new ArrayList<>();
        JsonNode run = e.get("run");
        if (run != null && !run.isNull()) {
            facts.add(Map.of(
                    "title", "Run", "value", String.valueOf(run.get("number").asInt())));
            facts.add(Map.of("title", "Started by", "value", startedBy(run)));
            facts.add(Map.of(
                    "title",
                    "Rows written",
                    "value",
                    grouped(run.get("rowsWritten").asLong())));
            JsonNode took = run.get("durationMs");
            if (took != null && !took.isNull()) facts.add(Map.of("title", "Took", "value", took(took.asLong())));
        }
        JsonNode schedule = e.get("schedule");
        if (schedule != null && !schedule.isNull()) {
            facts.add(Map.of("title", "Schedule", "value", nn(text(schedule, "description"))));
            facts.add(Map.of("title", "Owner", "value", nn(text(schedule, "owner"))));
        }
        if (!facts.isEmpty()) body.add(Map.of("type", "FactSet", "facts", facts));
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("body", body);
        card.put(
                "actions",
                List.of(Map.of("type", "Action.OpenUrl", "title", "Open in DataMine", "url", nn(text(e, "link")))));
        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
        attachment.put("content", card);
        Map<String, Object> message2 = new LinkedHashMap<>();
        message2.put("type", "message");
        message2.put("attachments", List.of(attachment));
        return mapper.writeValueAsString(message2);
    }

    // ------------------------------------------------------------------ shared

    private static List<String> facts(JsonNode e) {
        List<String> facts = new ArrayList<>();
        JsonNode run = e.get("run");
        if (run != null && !run.isNull()) {
            facts.add("run " + run.get("number").asInt());
            facts.add("started by " + startedBy(run));
            facts.add(grouped(run.get("rowsWritten").asLong()) + " rows written");
            JsonNode took = run.get("durationMs");
            if (took != null && !took.isNull()) facts.add(took(took.asLong()));
        }
        JsonNode schedule = e.get("schedule");
        if (schedule != null && !schedule.isNull()) {
            facts.add(nn(text(schedule, "description")));
            facts.add("owner " + nn(text(schedule, "owner")));
        }
        if (EventType.WEBHOOK_TEST.code().equals(text(e, "type"))) facts.add("a test");
        return facts;
    }

    private static String startedBy(JsonNode run) {
        String who = text(run, "startedBy");
        return "SCHEDULE".equals(text(run, "trigger")) ? "its schedule, as " + who : who;
    }

    private static NotificationLevel level(JsonNode e) {
        try {
            return NotificationLevel.valueOf(text(e, "level"));
        } catch (RuntimeException unknown) {
            return NotificationLevel.INFO;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static String nn(String text) {
        return text == null ? "" : text;
    }

    static String grouped(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    /** 0.4 s, 12.3 s, 4 min 05 s, 2 h 03 min. */
    static String took(long ms) {
        if (ms < 60_000) return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        long s = ms / 1000;
        if (s < 3600) return String.format(Locale.ROOT, "%d min %02d s", s / 60, s % 60);
        return String.format(Locale.ROOT, "%d h %02d min", s / 3600, s % 3600 / 60);
    }
}
