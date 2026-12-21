package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Where events are sent: a Slack or Teams channel, or any URL. The address and the signing secret are stored
 * encrypted ({@code SecretCipher}, bound to {@link #getUid()}); only a hint of the address is kept in clear.
 */
@Entity
@Table(name = "webhook")
public class Webhook {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** A random id that binds the encrypted values to this webhook (copied to another row they do not decrypt). */
    @Column(nullable = false, length = 36, unique = true)
    private String uid;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private WebhookKind kind;

    @Column(nullable = false, length = 4000)
    private String url;

    @Column(nullable = false, length = 300)
    private String urlHint;

    @Column(nullable = false, length = 500)
    private String secret;

    /** The subscribed event types, comma-separated. */
    @Column(nullable = false, length = 1000)
    private String events;

    @Column(nullable = false)
    private boolean enabled;

    /** Why DataMine switched it off (deliveries kept failing); cleared when someone switches it on. */
    @Column(length = 1000)
    private String pausedReason;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int failuresInRow;

    private Instant lastDeliveryAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private DeliveryStatus lastDeliveryStatus;

    @Column(nullable = false, length = 100)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(length = 100)
    private String updatedBy;

    private Instant updatedAt;

    @Version
    private long version;

    protected Webhook() {}

    public Webhook(String uid, String createdBy, Instant createdAt) {
        this.uid = uid;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    /** Name, kind, filter and switch; the address and secret are set apart (they are encrypted by the caller). */
    public void configure(
            String name, WebhookKind kind, Collection<EventType> events, boolean enabled, String user, Instant now) {
        this.name = name;
        this.kind = kind;
        this.events = events.stream().sorted().map(Enum::name).collect(Collectors.joining(","));
        if (enabled && !this.enabled) {
            this.pausedReason = null;
            this.failuresInRow = 0;
        }
        this.enabled = enabled;
        this.updatedBy = user;
        this.updatedAt = now;
    }

    public void setAddress(String encryptedUrl, String urlHint) {
        this.url = encryptedUrl;
        this.urlHint = urlHint;
    }

    public void setSecret(String encryptedSecret) {
        this.secret = encryptedSecret;
    }

    public boolean subscribes(EventType type) {
        return eventTypes().contains(type);
    }

    public Set<EventType> eventTypes() {
        if (events == null || events.isBlank()) return EnumSet.noneOf(EventType.class);
        return Arrays.stream(events.split(","))
                .map(String::trim)
                .filter(code ->
                        Arrays.stream(EventType.values()).anyMatch(t -> t.name().equals(code)))
                .map(EventType::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(EventType.class)));
    }

    /** A delivery ended (delivered or given up). Returns true when this switched the webhook off. */
    public boolean delivered(DeliveryStatus status, Instant at, int failuresBeforePause, String lastError) {
        this.lastDeliveryAt = at;
        this.lastDeliveryStatus = status;
        if (status == DeliveryStatus.DELIVERED) {
            this.failuresInRow = 0;
            return false;
        }
        this.failuresInRow++;
        if (enabled && failuresInRow >= failuresBeforePause) {
            this.enabled = false;
            this.pausedReason = Notification.cut(
                    failuresInRow + " deliveries in a row failed, so DataMine switched this webhook off. The last: "
                            + lastError,
                    1000);
            return true;
        }
        return false;
    }

    public Long getId() {
        return id;
    }

    public String getUid() {
        return uid;
    }

    public String getName() {
        return name;
    }

    public WebhookKind getKind() {
        return kind;
    }

    public String getUrl() {
        return url;
    }

    public String getUrlHint() {
        return urlHint;
    }

    public String getSecret() {
        return secret;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getPausedReason() {
        return pausedReason;
    }

    public int getFailuresInRow() {
        return failuresInRow;
    }

    public Instant getLastDeliveryAt() {
        return lastDeliveryAt;
    }

    public DeliveryStatus getLastDeliveryStatus() {
        return lastDeliveryStatus;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
