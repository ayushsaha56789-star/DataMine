package com.datamine.auth.domain;

import com.datamine.common.audit.AuditOutcome;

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

/** One line of the audit trail, written by any service. Never updated. */
@Entity
@Table(
        name = "audit_event",
        indexes = {
            @Index(name = "ix_audit_event_time", columnList = "occurred_at"),
            @Index(name = "ix_audit_event_user", columnList = "username"),
            @Index(name = "ix_audit_event_action", columnList = "action")
        })
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(nullable = false, length = 100)
    private String username;

    @Column(nullable = false, length = 60)
    private String service;

    @Column(nullable = false, length = 60)
    private String action;

    @Column(length = 255)
    private String target;

    @Column(length = 2000)
    private String details;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private AuditOutcome outcome;

    @Column(length = 64)
    private String ip;

    protected AuditEvent() {}

    public AuditEvent(
            Instant occurredAt,
            String username,
            String service,
            String action,
            String target,
            String details,
            AuditOutcome outcome,
            String ip) {
        this.occurredAt = occurredAt;
        this.username = username;
        this.service = service;
        this.action = action;
        this.target = target;
        this.details = details;
        this.outcome = outcome;
        this.ip = ip;
    }

    public Long getId() {
        return id;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getUsername() {
        return username;
    }

    public String getService() {
        return service;
    }

    public String getAction() {
        return action;
    }

    public String getTarget() {
        return target;
    }

    public String getDetails() {
        return details;
    }

    public AuditOutcome getOutcome() {
        return outcome;
    }

    public String getIp() {
        return ip;
    }
}
