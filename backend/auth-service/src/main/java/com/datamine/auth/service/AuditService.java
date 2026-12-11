package com.datamine.auth.service;

import com.datamine.auth.domain.AuditEvent;
import com.datamine.auth.dto.AdminDtos.AuditEventDto;
import com.datamine.auth.dto.AdminDtos.AuditQuery;
import com.datamine.auth.repository.AuditEventRepository;
import com.datamine.common.audit.AuditEntry;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.PageResponse;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Stores and searches the audit trail of all services. */
@Service
public class AuditService {

    private final AuditEventRepository events;

    public AuditService(AuditEventRepository events) {
        this.events = events;
    }

    /** Own transaction: the event is kept even when the action that produced it rolls back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void store(AuditEntry entry) {
        events.save(new AuditEvent(
                entry.timestamp() == null ? Instant.now() : entry.timestamp(),
                entry.username() == null || entry.username().isBlank() ? "system" : clip(entry.username(), 100),
                entry.service() == null || entry.service().isBlank() ? "unknown" : clip(entry.service(), 60),
                clip(entry.action().trim().toUpperCase(Locale.ROOT), 60),
                clip(entry.target(), 255),
                clip(entry.details(), 2000),
                entry.outcome() == null ? AuditOutcome.SUCCESS : entry.outcome(),
                clip(entry.ip(), 64)));
    }

    @Transactional(readOnly = true)
    public PageResponse<AuditEventDto> search(AuditQuery query, Integer page, Integer size) {
        Sort sort = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id"));
        return PageResponse.of(
                events.findAll(specification(query), PageResponse.request(page, size, sort)), AuditEventDto::from);
    }

    @Transactional(readOnly = true)
    public List<AuditEventDto> recent() {
        return events.findTop8ByOrderByOccurredAtDescIdDesc().stream()
                .map(AuditEventDto::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public long count(String action, AuditOutcome outcome, Instant since) {
        return events.countByActionAndOutcomeAndOccurredAtAfter(action, outcome, since);
    }

    private static Specification<AuditEvent> specification(AuditQuery q) {
        return (root, criteriaQuery, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (notBlank(q.search())) {
                String term = "%" + q.search().trim().toLowerCase(Locale.ROOT) + "%";
                where.add(cb.or(
                        cb.like(cb.lower(root.get("username")), term),
                        cb.like(cb.lower(root.get("action")), term),
                        cb.like(cb.lower(root.get("target")), term),
                        cb.like(cb.lower(root.get("details")), term),
                        cb.like(cb.lower(root.get("service")), term)));
            }
            if (notBlank(q.action()))
                where.add(cb.equal(root.get("action"), q.action().trim().toUpperCase(Locale.ROOT)));
            if (notBlank(q.username())) {
                where.add(cb.equal(
                        cb.lower(root.get("username")), q.username().trim().toLowerCase(Locale.ROOT)));
            }
            if (q.outcome() != null) where.add(cb.equal(root.get("outcome"), q.outcome()));
            if (q.from() != null) where.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), q.from()));
            if (q.to() != null) where.add(cb.lessThanOrEqualTo(root.get("occurredAt"), q.to()));
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String clip(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
