package com.datamine.connection.domain;

import com.datamine.dialect.DatabaseType;

import java.util.Map;
import java.util.Set;

/**
 * A checked and normalised connection form: trimmed text, defaults filled in, tags in lower case.
 *
 * @param password   the new password, or {@code null} to keep the stored one
 * @param properties plain-text values; a value equal to {@link #MASK} means "keep the stored value"
 */
public record ConnectionDraft(
        String name,
        DatabaseType type,
        String host,
        Integer port,
        String database,
        String username,
        String password,
        String defaultSchema,
        Environment environment,
        boolean ssl,
        String oracleConnectMode,
        String jdbcUrlOverride,
        Map<String, String> properties,
        String description,
        Set<String> tags) {

    /** What sensitive property values look like in responses; sending it back keeps the stored value. */
    public static final String MASK = "********";

    @Override
    public String toString() {
        return "ConnectionDraft[" + name + " " + type + " " + username + "@" + host + ":" + port + "/" + database + "]";
    }
}
