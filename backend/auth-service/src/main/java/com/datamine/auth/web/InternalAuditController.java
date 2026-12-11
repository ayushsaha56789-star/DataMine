package com.datamine.auth.web;

import com.datamine.auth.service.AuditService;
import com.datamine.common.audit.AuditEntry;
import com.datamine.common.web.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Audit events sent by the other services. Not routed by the gateway; protected by the internal key
 * ({@code X-Internal-Key}).
 */
@RestController
@RequestMapping("/internal/audit")
public class InternalAuditController {

    private final AuditService auditService;

    public InternalAuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void record(@RequestBody AuditEntry entry) {
        if (entry == null || entry.action() == null || entry.action().isBlank()) {
            throw ApiException.badRequest("action is required");
        }
        auditService.store(entry);
    }
}
