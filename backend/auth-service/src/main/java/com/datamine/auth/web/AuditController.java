package com.datamine.auth.web;

import com.datamine.auth.dto.AdminDtos.AdminStats;
import com.datamine.auth.dto.AdminDtos.AuditEventDto;
import com.datamine.auth.dto.AdminDtos.AuditQuery;
import com.datamine.auth.service.AdminService;
import com.datamine.auth.service.AuditService;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.PageResponse;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** The audit trail and the admin dashboard numbers. */
@RestController
@RequestMapping("/api")
public class AuditController {

    private final AuditService auditService;
    private final AdminService adminService;

    public AuditController(AuditService auditService, AdminService adminService) {
        this.auditService = auditService;
        this.adminService = adminService;
    }

    @GetMapping("/audit")
    @PreAuthorize("hasAuthority('AUDIT_READ')")
    public PageResponse<AuditEventDto> audit(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) AuditOutcome outcome,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return auditService.search(new AuditQuery(search, action, username, outcome, from, to), page, size);
    }

    @GetMapping("/admin/stats")
    @PreAuthorize("hasAuthority('DASHBOARD_VIEW')")
    public AdminStats stats() {
        return adminService.stats();
    }
}
