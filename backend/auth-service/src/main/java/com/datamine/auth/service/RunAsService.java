package com.datamine.auth.service;

import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.dto.AuthDtos.RunAsGrant;
import com.datamine.auth.dto.AuthDtos.RunAsRequest;
import com.datamine.auth.repository.UserRepository;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.security.Permission;
import com.datamine.common.web.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tokens for DataMine services that act for a user: a scheduled run starts as its schedule's owner. The user must
 * still exist, be enabled and hold every permission asked for, checked at that moment; the token carries only those
 * permissions and lasts a minute. Every request is in the audit trail.
 */
@Service
public class RunAsService {

    private final UserRepository users;
    private final TokenService tokens;
    private final AuditLogger audit;

    public RunAsService(UserRepository users, TokenService tokens, AuditLogger audit) {
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public RunAsGrant grant(RunAsRequest request) {
        if (request == null || request.username() == null || request.username().isBlank()) {
            throw ApiException.badRequest("username is required");
        }
        String username = AuthService.normalizeUsername(request.username());
        Set<Permission> wanted = permissions(request.permissions());
        String purpose = request.purpose() == null || request.purpose().isBlank()
                ? "a DataMine service"
                : request.purpose().strip();
        if (purpose.length() > 200) purpose = purpose.substring(0, 200);

        UserAccount user = users.findByUsername(username).orElse(null);
        if (user == null) {
            throw refused(username, purpose, HttpStatus.NOT_FOUND, "The user " + username + " no longer exists");
        }
        if (!user.isEnabled()) {
            throw refused(username, purpose, HttpStatus.CONFLICT, "The user " + username + " is disabled");
        }
        Set<Permission> missing = EnumSet.copyOf(wanted);
        missing.removeAll(user.permissions());
        if (!missing.isEmpty()) {
            String labels = missing.stream().map(p -> "\"" + p.label() + "\"").collect(Collectors.joining(" and "));
            throw refused(
                    username,
                    purpose,
                    HttpStatus.FORBIDDEN,
                    "The user " + username + " no longer has the permission" + (missing.size() > 1 ? "s " : " ")
                            + labels);
        }
        TokenService.IssuedToken token = tokens.issueRunAs(user, wanted, purpose);
        audit.record(user.getUsername(), "RUN_AS_TOKEN", user.getUsername(), purpose, AuditOutcome.SUCCESS);
        return new RunAsGrant(
                token.value(),
                token.expiresInSeconds(),
                user.getUsername(),
                wanted.stream().map(Enum::name).sorted().toList());
    }

    private ApiException refused(String username, String purpose, HttpStatus status, String message) {
        audit.record(username, "RUN_AS_TOKEN", username, purpose + ": " + message, AuditOutcome.FAILURE);
        return new ApiException(status, message);
    }

    private static Set<Permission> permissions(List<String> codes) {
        if (codes == null || codes.isEmpty()) throw ApiException.badRequest("permissions are required");
        Set<Permission> wanted = EnumSet.noneOf(Permission.class);
        for (String code : codes) {
            try {
                wanted.add(Permission.valueOf(code.trim().toUpperCase(Locale.ROOT)));
            } catch (RuntimeException e) {
                throw ApiException.badRequest("Unknown permission " + code);
            }
        }
        return wanted;
    }
}
