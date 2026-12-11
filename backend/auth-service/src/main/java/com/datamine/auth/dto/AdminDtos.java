package com.datamine.auth.dto;

import com.datamine.auth.domain.AuditEvent;
import com.datamine.common.audit.AuditOutcome;

import java.time.Instant;
import java.util.List;

/** Audit trail and dashboard statistics. */
public final class AdminDtos {

    private AdminDtos() {}

    public record AuditEventDto(
            Long id,
            Instant timestamp,
            String username,
            String service,
            String action,
            String target,
            String details,
            AuditOutcome outcome,
            String ip) {

        public static AuditEventDto from(AuditEvent e) {
            return new AuditEventDto(
                    e.getId(),
                    e.getOccurredAt(),
                    e.getUsername(),
                    e.getService(),
                    e.getAction(),
                    e.getTarget(),
                    e.getDetails(),
                    e.getOutcome(),
                    e.getIp());
        }
    }

    /** Filters of {@code GET /api/audit}; every field is optional. */
    public record AuditQuery(
            String search, String action, String username, AuditOutcome outcome, Instant from, Instant to) {}

    public record AdminStats(
            long users,
            long enabledUsers,
            long roles,
            long logins24h,
            long failedLogins24h,
            List<AuditEventDto> recentActivity) {}
}
