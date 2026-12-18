package com.datamine.migration.domain;

import java.util.Arrays;
import java.util.List;

/**
 * Something that happened to a migration, for messages in the app and for webhooks. The REST API uses the enum
 * names; webhook payloads and headers use {@link #code()}, such as {@code run.failed}.
 */
public enum EventType {
    RUN_COMPLETED("run.completed", NotificationLevel.SUCCESS, "Run completed", "A run finished without warnings."),
    RUN_COMPLETED_WITH_WARNINGS(
            "run.completed_with_warnings",
            NotificationLevel.WARNING,
            "Run completed with warnings",
            "A run finished, but skipped rows or found counts that do not match."),
    RUN_FAILED("run.failed", NotificationLevel.ERROR, "Run failed", "A run stopped because of an error."),
    RUN_STOPPED("run.stopped", NotificationLevel.WARNING, "Run stopped", "Someone stopped a run."),
    SCHEDULE_SKIPPED(
            "schedule.skipped",
            NotificationLevel.WARNING,
            "Scheduled run skipped",
            "A scheduled time came while the migration was still running."),
    SCHEDULE_NOT_STARTED(
            "schedule.not_started",
            NotificationLevel.ERROR,
            "Scheduled run did not start",
            "A scheduled time came, but the run could not start."),
    SCHEDULE_PAUSED(
            "schedule.paused",
            NotificationLevel.ERROR,
            "Schedule switched off",
            "DataMine switched a schedule off: its owner can no longer run it, or it kept failing to start."),
    /** Sent by a webhook's test button only. */
    WEBHOOK_TEST("webhook.test", NotificationLevel.INFO, "Test message", "Sent by a webhook's test button."),
    /** In the app only: DataMine switched a webhook off because its deliveries kept failing. */
    WEBHOOK_PAUSED(
            "webhook.paused",
            NotificationLevel.ERROR,
            "Webhook switched off",
            "DataMine switched a webhook off because its deliveries kept failing.");

    private final String code;
    private final NotificationLevel level;
    private final String label;
    private final String description;

    EventType(String code, NotificationLevel level, String label, String description) {
        this.code = code;
        this.level = level;
        this.label = label;
        this.description = description;
    }

    public String code() {
        return code;
    }

    public NotificationLevel level() {
        return level;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    /** The events a webhook can subscribe to (not the test, not the webhook's own switch-off). */
    public static List<EventType> subscribable() {
        return Arrays.stream(values())
                .filter(t -> t != WEBHOOK_TEST && t != WEBHOOK_PAUSED)
                .toList();
    }
}
