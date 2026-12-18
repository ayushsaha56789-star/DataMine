package com.datamine.connection.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.connection.config.ConnectionProperties;
import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.domain.SavedQuery;
import com.datamine.connection.dto.QueryDtos.SavedQueryRequest;
import com.datamine.connection.dto.QueryDtos.SavedQueryView;
import com.datamine.connection.repository.ConnectionRepository;
import com.datamine.connection.repository.SavedQueryRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Saved queries of the SQL workspace: each person's own, plus those others share. */
@Service
public class SavedQueryService {

    private final SavedQueryRepository queries;
    private final ConnectionRepository connections;
    private final ConnectionProperties properties;
    private final AuditLogger audit;
    private final Clock clock;

    public SavedQueryService(
            SavedQueryRepository queries,
            ConnectionRepository connections,
            ConnectionProperties properties,
            AuditLogger audit,
            Clock clock) {
        this.queries = queries;
        this.connections = connections;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<SavedQueryView> list() {
        String me = CurrentUser.username();
        List<SavedQuery> all = queries.visibleTo(me);
        Map<String, String> names = connectionNames(all);
        return all.stream()
                .map(q ->
                        SavedQueryView.from(q, q.getConnectionId() == null ? null : names.get(q.getConnectionId()), me))
                .toList();
    }

    @Transactional
    public SavedQueryView create(SavedQueryRequest request) {
        String me = CurrentUser.username();
        validate(request);
        int most = properties.sql().savedPerUser();
        if (queries.countByOwner(me) >= most) {
            throw ApiException.conflict(
                    "You have " + most + " saved queries, the most one person can keep: delete one");
        }
        if (queries.existsByOwnerAndNameKey(me, SavedQuery.key(request.name()))) throw nameTaken(request.name());
        SavedQuery q = new SavedQuery(me, clock.instant());
        apply(q, request);
        queries.save(q);
        audit.success("SAVED_QUERY_CREATE", q.getName(), q.isShared() ? "Shared with everyone who runs queries" : null);
        return view(q, me);
    }

    @Transactional
    public SavedQueryView update(Long id, SavedQueryRequest request) {
        String me = CurrentUser.username();
        SavedQuery q = owned(id, me);
        validate(request);
        if (queries.existsByOwnerAndNameKeyAndIdNot(me, SavedQuery.key(request.name()), id)) {
            throw nameTaken(request.name());
        }
        boolean wasShared = q.isShared();
        apply(q, request);
        audit.success(
                "SAVED_QUERY_UPDATE",
                q.getName(),
                wasShared == q.isShared() ? null : q.isShared() ? "Now shared" : "No longer shared");
        return view(q, me);
    }

    @Transactional
    public void delete(Long id) {
        SavedQuery q = owned(id, CurrentUser.username());
        queries.delete(q);
        audit.success("SAVED_QUERY_DELETE", q.getName(), null);
    }

    private void apply(SavedQuery q, SavedQueryRequest r) {
        q.apply(r.name(), r.description(), r.sql(), r.connectionId(), r.schema(), r.shared(), clock.instant());
    }

    /** The caller's own query; a query shared by someone else can be read but not changed. */
    private SavedQuery owned(Long id, String me) {
        SavedQuery q = queries.findById(id)
                .filter(x -> x.getOwner().equals(me) || x.isShared())
                .orElseThrow(() -> ApiException.notFound("Saved query", id));
        if (!q.getOwner().equals(me)) {
            throw ApiException.forbidden("Only " + q.getOwner() + ", who saved this query, can change or delete it");
        }
        return q;
    }

    private void validate(SavedQueryRequest r) {
        Map<String, String> errors = new HashMap<>();
        if (r.sql().length() > properties.sql().maxLength()) {
            errors.put("sql", "A query can have at most " + properties.sql().maxLength() + " characters");
        }
        String connectionId = r.connectionId() == null ? null : r.connectionId().trim();
        if (connectionId != null && !connectionId.isEmpty() && !connections.existsById(connectionId)) {
            errors.put("connectionId", "This connection does not exist");
        }
        if (!errors.isEmpty()) throw ApiException.invalid(errors);
    }

    private SavedQueryView view(SavedQuery q, String me) {
        String name = q.getConnectionId() == null
                ? null
                : connections
                        .findById(q.getConnectionId())
                        .map(ConnectionProfile::getName)
                        .orElse(null);
        return SavedQueryView.from(q, name, me);
    }

    private Map<String, String> connectionNames(List<SavedQuery> all) {
        Set<String> ids = all.stream()
                .map(SavedQuery::getConnectionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) return Map.of();
        return connections.findAllById(ids).stream()
                .collect(Collectors.toMap(ConnectionProfile::getId, ConnectionProfile::getName));
    }

    private static ApiException nameTaken(String name) {
        return ApiException.invalid(Map.of("name", "You already have a saved query named " + name.trim()));
    }
}
