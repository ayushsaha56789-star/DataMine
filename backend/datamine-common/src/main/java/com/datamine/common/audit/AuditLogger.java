package com.datamine.common.audit;

import com.datamine.common.security.CurrentUser;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;

/**
 * What services call to write the audit trail, e.g. {@code audit.success("CONNECTION_CREATE", name, "ORACLE")}.
 * The user and client IP are taken from the current request.
 */
public class AuditLogger {

    private static final int MAX_TEXT = 2000;

    private final AuditRecorder recorder;
    private final String serviceName;

    public AuditLogger(AuditRecorder recorder, String serviceName) {
        this.recorder = recorder;
        this.serviceName = serviceName;
    }

    public void success(String action, String target, String details) {
        record(CurrentUser.username(), action, target, details, AuditOutcome.SUCCESS);
    }

    public void failure(String action, String target, String details) {
        record(CurrentUser.username(), action, target, details, AuditOutcome.FAILURE);
    }

    /** For events where the user is known but not signed in yet, such as a login attempt. */
    public void record(String username, String action, String target, String details, AuditOutcome outcome) {
        recorder.record(new AuditEntry(
                Instant.now(),
                username == null || username.isBlank() ? CurrentUser.SYSTEM : clip(username, 100),
                serviceName,
                action,
                clip(target, 255),
                clip(details, MAX_TEXT),
                outcome,
                clientIp()));
    }

    private static String clientIp() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            HttpServletRequest request = servlet.getRequest();
            return request.getRemoteAddr();
        }
        return null;
    }

    static String clip(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
