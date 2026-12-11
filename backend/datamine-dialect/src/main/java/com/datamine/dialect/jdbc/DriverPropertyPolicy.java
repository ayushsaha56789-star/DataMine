package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.DatabaseType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guards the free-form parts of a connection: extra driver properties and a custom JDBC URL.
 *
 * <p>Some driver options make the driver load a class by name (socket factories, callbacks, plugins), look up
 * JNDI names, or write log and trace files on the DataMine server. They are refused, whether they come as a
 * property or inside a custom URL. A custom URL must also be for the engine that was chosen. The check runs when
 * a profile is saved and again every time a connection is opened.
 */
public final class DriverPropertyPolicy {

    /** Lower-case fragments of property names that are never accepted. */
    private static final List<String> DENIED_FRAGMENTS = List.of(
            "factory", "jndi", "class", "callback", "verifier", "plugin", "logger", "logfile", "logwriter", "trace");

    /** Credentials have their own fields; as properties they would be stored without encryption. */
    private static final Set<String> CREDENTIAL_KEYS = Set.of("user", "username", "password");

    /** {@code key=} pairs inside a URL: PostgreSQL {@code ?a=b&c=d}, SQL Server {@code ;a=b}, Db2 {@code :a=b;}. */
    private static final Pattern URL_KEY = Pattern.compile("([A-Za-z][A-Za-z0-9_.\\-]*)\\s*=");

    private static final String CREDENTIALS_IN_URL =
            "Do not put the user name or password in the URL: use their own fields";

    private DriverPropertyPolicy() {}

    /** The JDBC URL prefix a custom URL must start with. */
    public static String urlPrefix(DatabaseType type) {
        return switch (type) {
            case ORACLE -> "jdbc:oracle:thin:";
            case SQLSERVER -> "jdbc:sqlserver:";
            case POSTGRESQL -> "jdbc:postgresql:";
            case DB2 -> "jdbc:db2:";
        };
    }

    /** Why a driver property name is refused, or {@code null} when it is allowed. */
    public static String propertyProblem(String key) {
        if (key == null || key.isBlank()) return "Property names cannot be empty";
        String k = key.trim().toLowerCase(Locale.ROOT);
        if (CREDENTIAL_KEYS.contains(k)) return "Put the user name and password in their own fields";
        for (String fragment : DENIED_FRAGMENTS) {
            if (k.contains(fragment)) {
                return "Driver property '" + key.trim() + "' is not allowed: it can load code or write files on the"
                        + " DataMine server";
            }
        }
        return null;
    }

    /** Why a custom JDBC URL is refused, or {@code null} when it is allowed (or blank). */
    public static String urlProblem(DatabaseType type, String url) {
        if (url == null || url.isBlank()) return null;
        String u = url.trim();
        String prefix = urlPrefix(type);
        if (!u.toLowerCase(Locale.ROOT).startsWith(prefix)) {
            return "A custom URL for " + type.label() + " must start with " + prefix;
        }
        String rest = u.substring(prefix.length());
        // Oracle accepts jdbc:oracle:thin:user/password@host:port/service
        int at = rest.indexOf('@');
        if (type == DatabaseType.ORACLE && at > 0 && rest.substring(0, at).contains("/")) {
            return CREDENTIALS_IN_URL;
        }
        Matcher m = URL_KEY.matcher(rest);
        while (m.find()) {
            String key = m.group(1);
            if (CREDENTIAL_KEYS.contains(key.toLowerCase(Locale.ROOT))) return CREDENTIALS_IN_URL;
            String problem = propertyProblem(key);
            if (problem != null) return problem;
        }
        return null;
    }

    /** Every problem with the spec's properties and custom URL; empty when it is safe to connect. */
    public static List<String> problems(ConnectionSpec spec) {
        List<String> problems = new ArrayList<>();
        spec.properties().keySet().forEach(key -> {
            String problem = propertyProblem(key);
            if (problem != null) problems.add(problem);
        });
        String urlProblem;
        if (spec.jdbcUrlOverride() != null && !spec.jdbcUrlOverride().isBlank()) {
            urlProblem = urlProblem(spec.type(), spec.jdbcUrlOverride());
        } else {
            try {
                // defence in depth: the generated URL must not carry denied options either
                urlProblem = urlProblem(spec.type(), JdbcUrls.build(spec));
            } catch (IllegalArgumentException e) {
                urlProblem = e.getMessage();
            }
        }
        if (urlProblem != null) problems.add(urlProblem);
        return problems;
    }

    /** Throws {@link IllegalArgumentException} with the first problem, before any connection is opened. */
    public static void enforce(ConnectionSpec spec) {
        List<String> problems = problems(spec);
        if (!problems.isEmpty()) throw new IllegalArgumentException(problems.getFirst());
    }
}
