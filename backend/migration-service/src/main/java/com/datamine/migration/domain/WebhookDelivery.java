package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;

/**
 * One event on its way to one webhook, with every attempt's result. The event is stored as DataMine's JSON
 * ({@link #getPayload()}); the Slack or Teams form is made from it at each attempt, so a retry or a resend sends
 * the same content.
 */
@Entity
@Table(
        name = "webhook_delivery",
        indexes = {
            @Index(name = "ix_delivery_webhook", columnList = "webhookId, id"),
            @Index(name = "ix_delivery_due", columnList = "status, nextAttemptAt")
        })
public class WebhookDelivery {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long webhookId;

    /** The event's id, the same for every webhook that receives it (and for resends). */
    @Column(nullable = false, length = 36)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 40)
    private EventType eventType;

    @Column(nullable = false, length = 20000)
    private String payload;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private DeliveryStatus status;

    private int attempts;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant nextAttemptAt;
    private Instant lastAttemptAt;
    private Instant deliveredAt;

    /** The receiver's HTTP status of the last attempt; null when no answer came. */
    private Integer responseStatus;

    @Column(length = 1000)
    private String error;

    private Long durationMs;

    protected WebhookDelivery() {}

    public WebhookDelivery(Long webhookId, String eventId, EventType eventType, String payload, Instant now) {
        this.webhookId = webhookId;
        this.eventId = eventId;
        this.eventType = eventType;
        this.payload = payload;
        this.status = DeliveryStatus.PENDING;
        this.createdAt = now;
        this.nextAttemptAt = now;
    }

    /** Records an attempt: delivered, retried at {@code retryAt}, or given up when {@code retryAt} is null. */
    public void attempted(Instant at, long tookMs, Integer responseStatus, String error, boolean ok, Instant retryAt) {
        this.attempts++;
        this.lastAttemptAt = at;
        this.durationMs = tookMs;
        this.responseStatus = responseStatus;
        this.error = Notification.cut(error, 1000);
        if (ok) {
            this.status = DeliveryStatus.DELIVERED;
            this.deliveredAt = at;
            this.nextAttemptAt = null;
        } else if (retryAt != null) {
            this.status = DeliveryStatus.RETRYING;
            this.nextAttemptAt = retryAt;
        } else {
            this.status = DeliveryStatus.FAILED;
            this.nextAttemptAt = null;
        }
    }

    /** Kept from the dispatcher: the caller sends it itself (the test button). */
    public void hold() {
        this.nextAttemptAt = null;
    }

    /** Given up without an attempt (the webhook was removed or switched off). */
    public void abandon(String reason, Instant at) {
        this.status = DeliveryStatus.FAILED;
        this.error = Notification.cut(reason, 1000);
        this.lastAttemptAt = at;
        this.nextAttemptAt = null;
    }

    public boolean isFinished() {
        return status == DeliveryStatus.DELIVERED || status == DeliveryStatus.FAILED;
    }

    public Duration took() {
        return durationMs == null ? null : Duration.ofMillis(durationMs);
    }

    public Long getId() {
        return id;
    }

    public Long getWebhookId() {
        return webhookId;
    }

    public String getEventId() {
        return eventId;
    }

    public EventType getEventType() {
        return eventType;
    }

    public String getPayload() {
        return payload;
    }

    public DeliveryStatus getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public String getError() {
        return error;
    }

    public Long getDurationMs() {
        return durationMs;
    }
}
