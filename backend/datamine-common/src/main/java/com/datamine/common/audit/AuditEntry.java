package com.datamine.common.audit;

import java.time.Instant;

/**
 * One audit-trail event, as sent to {@code POST /internal/audit} on auth-service.
 *
 * @param action  upper-case verb such as {@code MIGRATION_START}
 * @param target  what was acted on (a connection name, a user name, ...)
 * @param details short free text
 */
public record AuditEntry(
        Instant timestamp,
        String username,
        String service,
        String action,
        String target,
        String details,
        AuditOutcome outcome,
        String ip) {}
