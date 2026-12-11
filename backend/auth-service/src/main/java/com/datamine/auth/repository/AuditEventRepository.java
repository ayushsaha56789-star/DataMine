package com.datamine.auth.repository;

import com.datamine.auth.domain.AuditEvent;
import com.datamine.common.audit.AuditOutcome;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.Instant;
import java.util.List;

public interface AuditEventRepository extends JpaRepository<AuditEvent, Long>, JpaSpecificationExecutor<AuditEvent> {

    long countByActionAndOutcomeAndOccurredAtAfter(String action, AuditOutcome outcome, Instant since);

    List<AuditEvent> findTop8ByOrderByOccurredAtDescIdDesc();
}
