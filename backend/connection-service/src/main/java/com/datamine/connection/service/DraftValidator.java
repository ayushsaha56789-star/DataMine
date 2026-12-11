package com.datamine.connection.service;

import com.datamine.common.web.ApiException;
import com.datamine.connection.domain.ConnectionDraft;
import com.datamine.connection.domain.Environment;
import com.datamine.connection.dto.ConnectionDtos.ConnectionRequest;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.DriverPropertyPolicy;
import com.datamine.dialect.jdbc.JdbcUrls;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Turns a connection form into a {@link ConnectionDraft}: trims text, fills defaults and checks the rules that
 * span several fields. Field annotations on {@link ConnectionRequest} have already run. Failures come back as one
 * 400 with an {@code errors} entry per field.
 */
final class DraftValidator {

    static final int MAX_TAG_LENGTH = 30;
    static final int MAX_PROPERTY_KEY = 200;
    static final int MAX_PROPERTY_VALUE = 2000;

    private DraftValidator() {}

    static ConnectionDraft toDraft(ConnectionRequest r) {
        Map<String, String> errors = new LinkedHashMap<>();
        DatabaseType type = r.type();

        String url = trimToNull(r.jdbcUrlOverride());
        String host = trimToNull(r.host());
        String database = trimToNull(r.database());
        if (url == null) {
            putIfProblem(errors, "host", JdbcUrls.hostProblem(type, host));
            putIfProblem(errors, "database", JdbcUrls.databaseProblem(type, database));
        } else {
            putIfProblem(errors, "jdbcUrlOverride", DriverPropertyPolicy.urlProblem(type, url));
            if (host != null) putIfProblem(errors, "host", JdbcUrls.hostProblem(type, host));
            if (database != null) putIfProblem(errors, "database", JdbcUrls.databaseProblem(type, database));
        }

        Map<String, String> properties = new LinkedHashMap<>();
        if (r.properties() != null) {
            r.properties().forEach((rawKey, rawValue) -> {
                String key = rawKey == null ? "" : rawKey.trim();
                String problem = DriverPropertyPolicy.propertyProblem(key);
                if (problem == null && key.length() > MAX_PROPERTY_KEY) {
                    problem = "Property names can have at most " + MAX_PROPERTY_KEY + " characters";
                }
                String value = rawValue == null ? "" : rawValue;
                if (problem == null && value.length() > MAX_PROPERTY_VALUE) {
                    problem = "The value of " + key + " can have at most " + MAX_PROPERTY_VALUE + " characters";
                }
                if (problem != null) {
                    errors.putIfAbsent("properties", problem);
                } else {
                    properties.put(key, value);
                }
            });
        }

        TreeSet<String> tags = new TreeSet<>();
        if (r.tags() != null) {
            for (String raw : r.tags()) {
                String tag = trimToNull(raw);
                if (tag == null) continue;
                if (tag.length() > MAX_TAG_LENGTH) {
                    errors.putIfAbsent("tags", "Tags can have at most " + MAX_TAG_LENGTH + " characters");
                    continue;
                }
                tags.add(tag.toLowerCase(Locale.ROOT));
            }
        }

        if (!errors.isEmpty()) throw ApiException.invalid(errors);

        String oracleMode = null;
        if (type == DatabaseType.ORACLE) {
            oracleMode = r.oracleConnectMode() == null ? "SERVICE_NAME" : r.oracleConnectMode();
        }
        return new ConnectionDraft(
                trimToNull(r.name()),
                type,
                host,
                r.port() == null ? type.defaultPort() : r.port(),
                database,
                r.username().trim(),
                r.password() == null || r.password().isEmpty() ? null : r.password(),
                trimToNull(r.defaultSchema()),
                r.environment() == null ? Environment.DEV : r.environment(),
                Boolean.TRUE.equals(r.ssl()),
                oracleMode,
                url,
                properties,
                trimToNull(r.description()),
                tags);
    }

    private static void putIfProblem(Map<String, String> errors, String field, String problem) {
        if (problem != null) errors.putIfAbsent(field, problem);
    }

    static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
