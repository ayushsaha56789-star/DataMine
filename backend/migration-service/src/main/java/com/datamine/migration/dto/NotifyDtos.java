package com.datamine.migration.dto;

import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.NotificationLevel;
import com.datamine.migration.domain.WebhookKind;

import java.time.Instant;
import java.util.List;

/** Messages in the app (the bell), watching a migration, and webhooks. */
public final class NotifyDtos {

    private NotifyDtos() {}

    /** One message for the signed-in user. {@code migrationId} and {@code run} say what it is about, when known. */
    public record NotificationDto(
            Long id,
            EventType type,
            NotificationLevel level,
            String title,
            String message,
            Long migrationId,
            Integer run,
            Instant createdAt,
            boolean read) {}

    /** What the bell needs every few seconds: how many are unread and the newest id (to spot new ones). */
    public record NotificationSummary(long unread, Long latestId) {}

    /** Whether the signed-in user watches the migration, and how many people do. */
    public record WatchDto(boolean watching, int watchers) {}

    /** An event a webhook can subscribe to, for the editor's list. */
    public record EventTypeDto(EventType type, String code, NotificationLevel level, String label, String description) {

        public static EventTypeDto of(EventType t) {
            return new EventTypeDto(t, t.code(), t.level(), t.label(), t.description());
        }
    }

    /**
     * A webhook as the user writes it. {@code url} is required to add one; when editing, a blank {@code url} keeps
     * the saved address (it is never shown again in full). {@code enabled} is true when left out.
     */
    public record WebhookRequest(String name, WebhookKind kind, String url, List<EventType> events, Boolean enabled) {}

    /** A webhook as the list and editor show it: the address only as a hint, never the secret. */
    public record WebhookDto(
            Long id,
            String name,
            WebhookKind kind,
            String urlHint,
            List<EventType> events,
            boolean enabled,
            String pausedReason,
            int failuresInRow,
            Instant lastDeliveryAt,
            DeliveryStatus lastDeliveryStatus,
            long openDeliveries,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt) {}

    /** A new webhook with its signing secret: the only time the secret is shown. */
    public record WebhookCreated(WebhookDto webhook, String secret) {}

    /** A new signing secret, shown once. */
    public record WebhookSecret(String secret) {}

    /** One delivery of an event to a webhook; {@code payload} is DataMine's JSON for the event. */
    public record DeliveryDto(
            Long id,
            Long webhookId,
            String eventId,
            EventType eventType,
            String eventCode,
            String title,
            DeliveryStatus status,
            int attempts,
            Instant createdAt,
            Instant nextAttemptAt,
            Instant lastAttemptAt,
            Instant deliveredAt,
            Integer responseStatus,
            String error,
            Long durationMs,
            String payload) {}

    /** What the test button got back. */
    public record TestResult(boolean ok, Integer responseStatus, String error, Long durationMs, DeliveryDto delivery) {}
}
