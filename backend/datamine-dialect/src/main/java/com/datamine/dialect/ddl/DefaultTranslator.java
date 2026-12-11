package com.datamine.dialect.ddl;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.types.CanonicalKind;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Translates column DEFAULT expressions between engines. Literals and the common "current date/time" functions are
 * translated; anything else (sequences, user functions) is dropped with a warning.
 */
public final class DefaultTranslator {

    /** {@code expression} is null when no DEFAULT should be written; {@code warning} explains a dropped default. */
    public record Result(String expression, String warning) {
        static final Result NONE = new Result(null, null);
    }

    private static final Pattern NUMBER = Pattern.compile("^[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?$");
    private static final Pattern STRING = Pattern.compile("^[nN]?'(([^']|'')*)'$");
    private static final Pattern PG_CAST = Pattern.compile("^(.*?)::[a-zA-Z_ ]+(\\(\\d+(,\\d+)?\\))?(\\[\\])?$");
    private static final Set<String> NOW = Set.of(
            "SYSDATE",
            "SYSTIMESTAMP",
            "CURRENT_TIMESTAMP",
            "CURRENT TIMESTAMP",
            "NOW()",
            "GETDATE()",
            "SYSDATETIME()",
            "GETUTCDATE()",
            "SYSUTCDATETIME()",
            "LOCALTIMESTAMP",
            "CURRENT_TIMESTAMP()",
            "TRANSACTION_TIMESTAMP()",
            "STATEMENT_TIMESTAMP()",
            "CLOCK_TIMESTAMP()",
            "SYSDATETIMEOFFSET()");
    private static final Set<String> TODAY = Set.of(
            "CURRENT_DATE",
            "CURRENT DATE",
            "TRUNC(SYSDATE)",
            "CONVERT(DATE,GETDATE())",
            "CAST(GETDATE() AS DATE)",
            "CURRENT_DATE()");

    private DefaultTranslator() {}

    public static Result translate(String rawDefault, CanonicalKind kind, Dialect source, Dialect target) {
        if (rawDefault == null) return Result.NONE;
        String value = normalize(rawDefault, source.type());
        if (value.isEmpty() || value.equalsIgnoreCase("NULL")) return Result.NONE;
        String upper = value.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        String compact = upper.replace(" ", "");

        if (upper.startsWith("NEXTVAL(") || upper.contains(".NEXTVAL") || upper.startsWith("NEXT VALUE FOR")) {
            return Result.NONE; // sequence-backed: handled as an identity column
        }
        if (NOW.contains(upper) || upper.matches("^(CURRENT_TIMESTAMP|SYSTIMESTAMP|LOCALTIMESTAMP)\\(\\d\\)$")) {
            if (kind == CanonicalKind.DATE) return new Result(target.currentDate(), null);
            if (kind.isTemporal()) return new Result(target.currentTimestamp(), null);
            return dropped(rawDefault);
        }
        if (TODAY.contains(upper) || TODAY.contains(compact)) {
            if (kind.isTemporal())
                return new Result(kind == CanonicalKind.DATE ? target.currentDate() : target.currentTimestamp(), null);
            return dropped(rawDefault);
        }
        if (kind == CanonicalKind.BOOLEAN) {
            Boolean b = switch (upper) {
                case "1", "TRUE", "'1'", "'T'", "'Y'", "B'1'" -> Boolean.TRUE;
                case "0", "FALSE", "'0'", "'F'", "'N'", "B'0'" -> Boolean.FALSE;
                default -> null;
            };
            return b == null ? dropped(rawDefault) : new Result(target.booleanLiteral(b), null);
        }
        if (NUMBER.matcher(value).matches()) {
            return kind.isNumeric() || kind.isText()
                    ? new Result(kind.isText() ? "'" + value + "'" : value, null)
                    : dropped(rawDefault);
        }
        var m = STRING.matcher(value);
        if (m.matches()) {
            String literal = m.group(1);
            if (kind.isNumeric()) {
                String unquoted = literal.replace("''", "'");
                return NUMBER.matcher(unquoted).matches() ? new Result(unquoted, null) : dropped(rawDefault);
            }
            if (kind.isText()
                    || kind == CanonicalKind.UUID
                    || kind == CanonicalKind.JSON
                    || kind == CanonicalKind.XML) {
                boolean national = target.type() == DatabaseType.SQLSERVER
                        && (kind == CanonicalKind.NCHAR
                                || kind == CanonicalKind.NVARCHAR
                                || kind == CanonicalKind.NCLOB);
                return new Result((national ? "N'" : "'") + literal + "'", null);
            }
            return dropped(rawDefault);
        }
        return dropped(rawDefault);
    }

    /** Strips SQL Server parentheses, PostgreSQL casts and whitespace. */
    static String normalize(String raw, DatabaseType sourceType) {
        String v = raw.strip();
        while (v.startsWith("(") && v.endsWith(")") && balanced(v.substring(1, v.length() - 1))) {
            v = v.substring(1, v.length() - 1).strip();
        }
        if (sourceType == DatabaseType.POSTGRESQL) {
            var m = PG_CAST.matcher(v);
            while (m.matches()) {
                v = m.group(1).strip();
                m = PG_CAST.matcher(v);
            }
            while (v.startsWith("(") && v.endsWith(")") && balanced(v.substring(1, v.length() - 1))) {
                v = v.substring(1, v.length() - 1).strip();
            }
        }
        return v;
    }

    private static boolean balanced(String s) {
        int depth = 0;
        boolean quoted = false;
        for (char c : s.toCharArray()) {
            if (c == '\'') quoted = !quoted;
            if (quoted) continue;
            if (c == '(') depth++;
            if (c == ')' && --depth < 0) return false;
        }
        return depth == 0;
    }

    private static Result dropped(String raw) {
        return new Result(null, "Default " + raw.strip() + " was not translated");
    }
}
