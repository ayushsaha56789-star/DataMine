package com.datamine.auth.service;

import com.datamine.auth.dto.AdminDtos.AdminStats;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.repository.UserRepository;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.security.Permission;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Numbers for the admin dashboard. */
@Service
public class AdminService {

    private final UserRepository users;
    private final RoleRepository roles;
    private final AuditService audit;
    private final Clock clock;

    public AdminService(UserRepository users, RoleRepository roles, AuditService audit, Clock clock) {
        this.users = users;
        this.roles = roles;
        this.audit = audit;
        this.clock = clock;
    }

    /** Recent activity is only included for callers who may read the audit trail. */
    @Transactional(readOnly = true)
    public AdminStats stats() {
        Instant since = clock.instant().minus(Duration.ofHours(24));
        return new AdminStats(
                users.count(),
                users.countByEnabledTrue(),
                roles.count(),
                audit.count(AuthService.LOGIN, AuditOutcome.SUCCESS, since),
                audit.count(AuthService.LOGIN, AuditOutcome.FAILURE, since),
                CurrentUser.has(Permission.AUDIT_READ) ? audit.recent() : List.of());
    }
}
