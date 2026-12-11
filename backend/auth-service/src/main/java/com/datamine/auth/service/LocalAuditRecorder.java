package com.datamine.auth.service;

import com.datamine.common.audit.AuditEntry;
import com.datamine.common.audit.AuditRecorder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** auth-service owns the audit trail, so it writes its own events straight to the database. */
@Component
public class LocalAuditRecorder implements AuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(LocalAuditRecorder.class);

    private final AuditService auditService;

    public LocalAuditRecorder(AuditService auditService) {
        this.auditService = auditService;
    }

    @Override
    public void record(AuditEntry entry) {
        try {
            auditService.store(entry);
        } catch (RuntimeException ex) {
            log.warn("Audit event {} by {} was not stored: {}", entry.action(), entry.username(), ex.getMessage());
        }
    }
}
