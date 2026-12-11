package com.datamine.connection.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.connection.config.ConnectionProperties;
import com.datamine.connection.domain.ConnectionDraft;
import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.domain.Environment;
import com.datamine.connection.domain.TestStatus;
import com.datamine.connection.dto.ConnectionDtos.ConnectionDto;
import com.datamine.connection.dto.ConnectionDtos.ConnectionRequest;
import com.datamine.connection.dto.ConnectionDtos.ConnectionStats;
import com.datamine.connection.dto.ConnectionDtos.TestResult;
import com.datamine.connection.dto.ConnectionDtos.TypeInfo;
import com.datamine.connection.repository.ConnectionRepository;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.jdbc.JdbcUrls;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Connection profiles: list, create, update, delete, test and statistics. */
@Service
public class ConnectionService {

    private static final int MAX_TEST_MESSAGE = 1000;
    private static final int MAX_SERVER_VERSION = 255;

    private final ConnectionRepository repository;
    private final CredentialService credentials;
    private final ConnectionProperties properties;
    private final AuditLogger audit;
    private final Clock clock;

    public ConnectionService(
            ConnectionRepository repository,
            CredentialService credentials,
            ConnectionProperties properties,
            AuditLogger audit,
            Clock clock) {
        this.repository = repository;
        this.credentials = credentials;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    public List<TypeInfo> types() {
        return Arrays.stream(DatabaseType.values()).map(TypeInfo::from).toList();
    }

    @Transactional(readOnly = true)
    public List<ConnectionDto> list(String search, String type, String environment) {
        DatabaseType wantedType = parseType(type);
        Environment wantedEnvironment = parseEnvironment(environment);
        String q = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        return repository.findAll().stream()
                .filter(p -> wantedType == null || p.getType() == wantedType)
                .filter(p -> wantedEnvironment == null || p.getEnvironment() == wantedEnvironment)
                .filter(p -> q.isEmpty() || searchText(p).contains(q))
                .sorted(Comparator.comparing(ConnectionProfile::getName, String.CASE_INSENSITIVE_ORDER))
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public ConnectionDto get(String id) {
        return toDto(find(id));
    }

    @Transactional
    public ConnectionDto create(ConnectionRequest request) {
        ConnectionDraft draft = DraftValidator.toDraft(request);
        requireUniqueName(draft.name(), null);
        String user = CurrentUser.username();
        Instant now = clock.instant();
        ConnectionProfile profile = new ConnectionProfile(user, now);
        profile.apply(draft, user, now);
        profile.setPasswordSecret(credentials.encryptPassword(profile.getId(), draft.password()));
        profile.replaceProperties(credentials.sealProperties(profile.getId(), draft.properties(), Map.of()));
        repository.saveAndFlush(profile);
        audit.success("CONNECTION_CREATE", profile.getName(), summary(profile));
        return toDto(profile);
    }

    @Transactional
    public ConnectionDto update(String id, ConnectionRequest request) {
        ConnectionProfile profile = find(id);
        ConnectionDraft draft = DraftValidator.toDraft(request);
        requireUniqueName(draft.name(), id);
        Map<String, String> sealed =
                credentials.sealProperties(id, draft.properties(), Map.copyOf(profile.getProperties()));
        List<String> changed = new ArrayList<>();
        boolean reachChanged = describeChanges(profile, draft, changed);

        profile.apply(draft, CurrentUser.username(), clock.instant());
        if (draft.password() != null) profile.setPasswordSecret(credentials.encryptPassword(id, draft.password()));
        profile.replaceProperties(sealed);
        if (reachChanged) profile.clearTestResult();
        repository.saveAndFlush(profile);
        audit.success(
                "CONNECTION_UPDATE",
                profile.getName(),
                changed.isEmpty() ? "No changes" : "Changed: " + String.join(", ", changed));
        return toDto(profile);
    }

    @Transactional
    public void delete(String id) {
        ConnectionProfile profile = find(id);
        repository.delete(profile);
        audit.success("CONNECTION_DELETE", profile.getName(), summary(profile));
    }

    /**
     * Tests the connection form without saving it. With {@code connectionId} (edit form) a blank password and
     * masked properties are taken from the saved profile.
     */
    public TestResult testDraft(ConnectionRequest request, String connectionId) {
        ConnectionDraft draft = DraftValidator.toDraft(request);
        ResolvedConnection connection = credentials.resolveDraft(draft, connectionId);
        TestResult result = test(connection.spec());
        auditTest(connection.name(), "Unsaved form. ", result);
        return result;
    }

    /** Tests a saved profile and stores the outcome on it. */
    public TestResult testSaved(String id) {
        ResolvedConnection connection = credentials.resolve(id);
        TestResult result = test(connection.spec());
        repository.recordTest(
                id,
                result.success() ? TestStatus.SUCCESS : TestStatus.FAILED,
                clip(result.message(), MAX_TEST_MESSAGE),
                clock.instant(),
                result.success() ? serverVersion(result) : null);
        auditTest(connection.name(), "", result);
        return result;
    }

    @Transactional(readOnly = true)
    public ConnectionStats stats() {
        Map<DatabaseType, Long> byType = new EnumMap<>(DatabaseType.class);
        Arrays.stream(DatabaseType.values()).forEach(t -> byType.put(t, 0L));
        Map<Environment, Long> byEnvironment = new EnumMap<>(Environment.class);
        Arrays.stream(Environment.values()).forEach(e -> byEnvironment.put(e, 0L));
        long healthy = 0, failing = 0, untested = 0, total = 0;
        for (ConnectionProfile p : repository.findAll()) {
            total++;
            byType.merge(p.getType(), 1L, Long::sum);
            byEnvironment.merge(p.getEnvironment(), 1L, Long::sum);
            if (p.getLastTestStatus() == null) untested++;
            else if (p.getLastTestStatus() == TestStatus.SUCCESS) healthy++;
            else failing++;
        }
        return new ConnectionStats(total, byType, byEnvironment, healthy, failing, untested);
    }

    // ------------------------------------------------------------------ helpers

    private TestResult test(ConnectionSpec spec) {
        return TestResult.from(ConnectionTester.test(spec, properties.testTimeoutSeconds()));
    }

    private void auditTest(String target, String prefix, TestResult result) {
        if (result.success()) {
            audit.success("CONNECTION_TEST", target, prefix + result.message());
        } else {
            audit.failure("CONNECTION_TEST", target, prefix + result.message());
        }
    }

    private ConnectionProfile find(String id) {
        return repository.findById(id).orElseThrow(() -> ApiException.notFound("Connection", id));
    }

    private void requireUniqueName(String name, String id) {
        if (name == null) throw ApiException.invalid(Map.of("name", "Give the connection a name"));
        String key = ConnectionProfile.nameKey(name);
        boolean taken = id == null ? repository.existsByNameKey(key) : repository.existsByNameKeyAndIdNot(key, id);
        if (taken) throw ApiException.conflict("A connection named '" + name + "' already exists");
    }

    /**
     * Lists the changed fields (never their values) and tells whether anything that decides how the connection
     * opens has changed.
     */
    private static boolean describeChanges(ConnectionProfile p, ConnectionDraft d, List<String> changed) {
        diff(changed, "type", p.getType(), d.type());
        diff(changed, "host", p.getHost(), d.host());
        diff(changed, "port", p.getPort(), d.port());
        diff(changed, "database", p.getDatabase(), d.database());
        diff(changed, "username", p.getUsername(), d.username());
        if (d.password() != null) changed.add("password");
        diff(changed, "ssl", p.isSsl(), d.ssl());
        diff(changed, "oracleConnectMode", p.getOracleConnectMode(), d.oracleConnectMode());
        diff(changed, "jdbcUrlOverride", p.getJdbcUrlOverride(), d.jdbcUrlOverride());
        if (propertiesChanged(p.getProperties(), d.properties())) changed.add("properties");
        boolean reachChanged = !changed.isEmpty();
        diff(changed, "name", p.getName(), d.name());
        diff(changed, "defaultSchema", p.getDefaultSchema(), d.defaultSchema());
        diff(changed, "environment", p.getEnvironment(), d.environment());
        diff(changed, "description", p.getDescription(), d.description());
        diff(changed, "tags", p.getTags(), d.tags());
        return reachChanged;
    }

    private static boolean propertiesChanged(Map<String, String> stored, Map<String, String> draft) {
        if (!stored.keySet().equals(draft.keySet())) return true;
        for (Map.Entry<String, String> e : draft.entrySet()) {
            boolean sensitive = CredentialService.isSensitive(e.getKey());
            if (sensitive
                    ? !ConnectionDraft.MASK.equals(e.getValue())
                    : !e.getValue().equals(stored.get(e.getKey()))) return true;
        }
        return false;
    }

    private static void diff(List<String> changed, String field, Object before, Object after) {
        if (!Objects.equals(before, after)) changed.add(field);
    }

    private static String summary(ConnectionProfile p) {
        String where =
                p.getJdbcUrlOverride() != null ? "custom URL" : p.getHost() + ":" + p.getPort() + "/" + p.getDatabase();
        return p.getType() + " " + p.getUsername() + "@" + where + " (" + p.getEnvironment() + ")";
    }

    private static String searchText(ConnectionProfile p) {
        return String.join(
                        " ",
                        p.getName(),
                        p.getType().name(),
                        p.getType().label(),
                        Objects.toString(p.getHost(), ""),
                        Objects.toString(p.getDatabase(), ""),
                        Objects.toString(p.getUsername(), ""),
                        Objects.toString(p.getDescription(), ""),
                        String.join(" ", p.getTags()))
                .toLowerCase(Locale.ROOT);
    }

    private static DatabaseType parseType(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return DatabaseType.parse(value);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    private static Environment parseEnvironment(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Environment.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown environment '" + value.trim() + "': use DEV, QA, STAGING or PROD");
        }
    }

    /** "PostgreSQL 17.2"; Oracle already puts the product name in its (multi-line) version banner. */
    private static String serverVersion(TestResult r) {
        String version = r.databaseVersion() == null
                ? ""
                : r.databaseVersion().lines().findFirst().orElse("");
        String product = r.databaseProduct() == null ? "" : r.databaseProduct();
        String text = version.contains(product) ? version : (product + " " + version).trim();
        return text.isEmpty() ? null : clip(text, MAX_SERVER_VERSION);
    }

    private static String clip(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max - 1) + "…";
    }

    private ConnectionDto toDto(ConnectionProfile p) {
        return new ConnectionDto(
                p.getId(),
                p.getName(),
                p.getType(),
                p.getHost(),
                p.getPort(),
                p.getDatabase(),
                p.getUsername(),
                p.hasPassword(),
                p.getDefaultSchema(),
                p.getEnvironment(),
                p.isSsl(),
                p.getOracleConnectMode(),
                p.getJdbcUrlOverride(),
                jdbcUrl(p),
                CredentialService.masked(p.getProperties()),
                p.getDescription(),
                p.getTags().stream().sorted().toList(),
                p.getLastTestStatus(),
                p.getLastTestMessage(),
                p.getLastTestedAt(),
                p.getServerVersion(),
                p.getCreatedBy(),
                p.getCreatedAt(),
                p.getUpdatedBy(),
                p.getUpdatedAt());
    }

    private static String jdbcUrl(ConnectionProfile p) {
        try {
            return JdbcUrls.build(new ConnectionSpec(
                    p.getType(),
                    p.getHost(),
                    p.getPort(),
                    p.getDatabase(),
                    null,
                    null,
                    p.isSsl(),
                    p.getOracleConnectMode(),
                    p.getJdbcUrlOverride(),
                    Map.of()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
