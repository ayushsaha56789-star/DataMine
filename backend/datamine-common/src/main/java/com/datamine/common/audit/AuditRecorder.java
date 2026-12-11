package com.datamine.common.audit;

/** Stores audit events. auth-service saves them itself; every other service sends them to auth-service. */
public interface AuditRecorder {

    /** Must not throw: losing an audit event must never fail the user's action. */
    void record(AuditEntry entry);
}
