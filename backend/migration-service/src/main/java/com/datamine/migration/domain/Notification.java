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

import java.time.Instant;

/** A message in a user's bell: a run of theirs (or of a migration they watch) ended, or a schedule needs them. */
@Entity
@Table(
        name = "notification",
        indexes = {
            @Index(name = "ix_notification_recipient", columnList = "recipient, id"),
            @Index(name = "ix_notification_created", columnList = "createdAt")
        })
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String recipient;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 40)
    private EventType type;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private NotificationLevel level;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(length = 1000)
    private String message;

    private Long migrationId;

    @Column(name = "run_number")
    private Integer run;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant readAt;

    protected Notification() {}

    public Notification(
            String recipient,
            EventType type,
            String title,
            String message,
            Long migrationId,
            Integer run,
            Instant createdAt) {
        this.recipient = recipient;
        this.type = type;
        this.level = type.level();
        this.title = cut(title, 200);
        this.message = cut(message, 1000);
        this.migrationId = migrationId;
        this.run = run;
        this.createdAt = createdAt;
    }

    static String cut(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    public void markRead(Instant at) {
        if (readAt == null) readAt = at;
    }

    public Long getId() {
        return id;
    }

    public String getRecipient() {
        return recipient;
    }

    public EventType getType() {
        return type;
    }

    public NotificationLevel getLevel() {
        return level;
    }

    public String getTitle() {
        return title;
    }

    public String getMessage() {
        return message;
    }

    public Long getMigrationId() {
        return migrationId;
    }

    public Integer getRun() {
        return run;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getReadAt() {
        return readAt;
    }
}
