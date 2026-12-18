package com.datamine.dialect.sql;

import com.datamine.dialect.DatabaseType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks that SQL typed by a person is one statement that only reads, before it runs in the SQL workspace. It is
 * the first of several guards: the statement then runs in a read-only transaction where the engine has one
 * (PostgreSQL, Oracle), is always rolled back, has a time limit, and runs as the connection's own database user
 * with that user's rights, which are what really limits it.
 *
 * <p>The text is split into tokens the way the engine splits it: comments, strings and quoted names are skipped
 * with each engine's rules (PostgreSQL dollar quotes and {@code E'...'}, Oracle {@code q'[...]'}, SQL Server
 * {@code [names]}), and numbers, words and names use the engine's characters. What could be read two ways is
 * refused instead of guessed: comments inside comments, text that never closes a string, control characters.
 * A statement is accepted when:
 * <ul>
 *   <li>it is one statement: a {@code ;} may only end it;</li>
 *   <li>its first word reads: {@code SELECT} or {@code WITH}; on PostgreSQL also {@code VALUES}, {@code TABLE},
 *       {@code SHOW} and {@code EXPLAIN}, on Db2 also {@code VALUES};</li>
 *   <li>no word in it changes data or the database: {@code INSERT}, {@code UPDATE}, {@code DELETE},
 *       {@code MERGE}, {@code INTO} ({@code SELECT ... INTO} creates a table), DDL, grants, {@code CALL} and
 *       {@code EXEC}, sequence steps ({@code NEXTVAL}, {@code NEXT VALUE FOR}); on PostgreSQL
 *       {@code EXPLAIN ANALYZE} (which runs the statement); on SQL Server, where statements need no separator,
 *       the statements that act on the server ({@code SHUTDOWN}, {@code KILL}, {@code BACKUP}, ...), locking
 *       hints and {@code OPENROWSET}-like remote reads;</li>
 *   <li>it calls none of the well-known functions that act outside the query: PostgreSQL's {@code dblink},
 *       server signals, files and SQL run from text ({@code query_to_xml}); Oracle's network, file and job
 *       packages ({@code UTL_HTTP}, {@code UTL_FILE}, {@code DBMS_SQL}, ...); Db2's HTTP functions. These are
 *       refused in quotes too. Such lists cannot be complete; the database user's rights are the real limit.</li>
 * </ul>
 * A table or column named like a refused word still works in double quotes (or brackets on SQL Server).
 *
 * <p>On PostgreSQL the text is read with {@code standard_conforming_strings} on (backslashes are plain
 * characters in ordinary strings); the query service turns that setting on before it runs the statement.
 */
public final class ReadOnlySql {

    /** Why a statement is not run; the message is meant for the person who typed it. */
    public static final class Refused extends IllegalArgumentException {
        Refused(String message) {
            super(message);
        }
    }

    /** Words that change something wherever they stand; in quotes they are only names. */
    private static final Set<String> KEYWORDS = Set.of(
            "INSERT",
            "UPDATE",
            "DELETE",
            "MERGE",
            "INTO",
            "DROP",
            "CREATE",
            "ALTER",
            "GRANT",
            "REVOKE",
            "COMMIT",
            "ROLLBACK",
            "CALL",
            "EXEC",
            "EXECUTE");

    private static final Map<DatabaseType, Set<String>> ENGINE_KEYWORDS = Map.of(
            DatabaseType.POSTGRESQL,
            Set.of("ANALYZE", "ANALYSE"),
            DatabaseType.SQLSERVER,
            Set.of(
                    "TRUNCATE",
                    "DENY",
                    "BACKUP",
                    "RESTORE",
                    "DBCC",
                    "KILL",
                    "SHUTDOWN",
                    "RECONFIGURE",
                    "CHECKPOINT",
                    "BULK",
                    "OPENROWSET",
                    "OPENQUERY",
                    "OPENDATASOURCE",
                    "SETUSER",
                    "REVERT",
                    "UPDATETEXT",
                    "WRITETEXT",
                    "RECEIVE",
                    "SEND",
                    "UPDLOCK",
                    "XLOCK",
                    "TABLOCKX"),
            DatabaseType.ORACLE,
            Set.of(),
            DatabaseType.DB2,
            Set.of());

    /** Two words in a row that change something. */
    private static final Map<DatabaseType, Set<String>> ENGINE_PAIRS = Map.of(
            DatabaseType.SQLSERVER,
            Set.of("NEXT VALUE", "ENABLE TRIGGER", "DISABLE TRIGGER"),
            DatabaseType.DB2,
            Set.of("NEXT VALUE"),
            DatabaseType.POSTGRESQL,
            Set.of(),
            DatabaseType.ORACLE,
            Set.of());

    /** Functions and packages that act outside the query, bare or quoted; a final {@code *} matches a prefix. */
    private static final List<String> ROUTINES = List.of("NEXTVAL", "SETVAL");

    private static final Map<DatabaseType, List<String>> ENGINE_ROUTINES = Map.of(
            DatabaseType.POSTGRESQL,
            List.of(
                    "DBLINK*",
                    "PG_TERMINATE_BACKEND",
                    "PG_CANCEL_BACKEND",
                    "PG_RELOAD_CONF",
                    "PG_ROTATE_LOGFILE",
                    "PG_LOGFILE_ROTATE",
                    "PG_PROMOTE",
                    "PG_SWITCH_WAL",
                    "PG_CREATE_*",
                    "PG_DROP_*",
                    "PG_REPLICATION_*",
                    "PG_LOGICAL_*",
                    "PG_WAL_REPLAY_*",
                    "PG_BACKUP_*",
                    "PG_START_BACKUP",
                    "PG_STOP_BACKUP",
                    "PG_READ_FILE",
                    "PG_READ_BINARY_FILE",
                    "PG_LS_*",
                    "PG_STAT_FILE",
                    "PG_STAT_RESET*",
                    "PG_FILE_*",
                    "LO_IMPORT",
                    "LO_EXPORT",
                    "SET_CONFIG",
                    "QUERY_TO_XML*",
                    "TS_STAT"),
            DatabaseType.ORACLE,
            List.of(
                    "DBMS_SQL",
                    "DBMS_SYS_SQL",
                    "DBMS_SCHEDULER",
                    "DBMS_JOB",
                    "DBMS_LDAP",
                    "DBMS_JAVA",
                    "DBMS_PIPE",
                    "DBMS_AQ*",
                    "DBMS_NETWORK_ACL*",
                    "UTL_HTTP",
                    "UTL_TCP",
                    "UTL_SMTP",
                    "UTL_MAIL",
                    "UTL_FILE",
                    "UTL_INADDR",
                    "HTTPURITYPE"),
            DatabaseType.DB2,
            List.of("HTTPGET*", "HTTPPOST*", "HTTPPUT*", "HTTPDELETE*", "HTTPHEAD*"),
            DatabaseType.SQLSERVER,
            List.of());

    private static final char BOM = (char) 0xFEFF;
    private static final char LINE_SEPARATOR = (char) 0x2028;
    private static final char PARAGRAPH_SEPARATOR = (char) 0x2029;

    private ReadOnlySql() {}

    /**
     * The statement to run: the text with line breaks made {@code \n}, without what surrounds the statement
     * (blanks, comments, a final {@code ;}).
     *
     * @throws Refused when it is empty, more than one statement, or may change something
     */
    public static String check(DatabaseType engine, String sql) {
        if (sql == null || sql.isBlank()) throw new Refused("Type a query to run");
        String text = normalize(sql);
        List<Token> tokens = tokens(engine, text);

        // a ";" may end the statement (and stand before it, as in ";WITH"); nothing may follow it
        int first = 0;
        while (first < tokens.size() && tokens.get(first).kind() == Kind.SEMICOLON) first++;
        int last = tokens.size() - 1;
        while (last >= first && tokens.get(last).kind() == Kind.SEMICOLON) last--;
        if (first > last) throw new Refused("Type a query to run");
        for (int i = first; i <= last; i++) {
            if (tokens.get(i).kind() == Kind.SEMICOLON) {
                throw new Refused("Run one statement at a time: a ';' may only end the query");
            }
        }

        // the first word after any "(" says what the statement does; a quoted name there could call a procedure
        int k = first;
        while (k < last && tokens.get(k).is("(")) k++;
        Token lead = tokens.get(k);
        if (lead.kind() != Kind.WORD || !leads(engine).contains(lead.text())) {
            throw new Refused("Only queries that read can run here: start with " + describe(leads(engine))
                    + (lead.kind() == Kind.WORD ? " (not " + lead.text() + ")" : ""));
        }

        Token previous = null;
        for (int i = first; i <= last; i++) {
            Token t = tokens.get(i);
            if (t.kind() == Kind.WORD) {
                if (KEYWORDS.contains(t.text()) || ENGINE_KEYWORDS.get(engine).contains(t.text())) {
                    throw new Refused(notAllowed(t.text())
                            + " (a table or column with this name works in double quotes"
                            + (engine == DatabaseType.SQLSERVER ? " or brackets" : "") + ")");
                }
                if (previous != null && previous.kind() == Kind.WORD) {
                    String pair = previous.text() + " " + t.text();
                    if (ENGINE_PAIRS.get(engine).contains(pair)) throw new Refused(notAllowed(pair));
                }
            }
            if ((t.kind() == Kind.WORD || t.kind() == Kind.NAME) && routine(engine, t.text())) {
                throw new Refused(notAllowed(t.text()) + ": it acts outside the query");
            }
            previous = t;
        }
        return text.substring(tokens.get(first).start(), tokens.get(last).end());
    }

    private static String notAllowed(String what) {
        return "Only queries that read can run here: " + what + " is not allowed";
    }

    private static Set<String> leads(DatabaseType engine) {
        return switch (engine) {
            case POSTGRESQL -> Set.of("SELECT", "WITH", "VALUES", "TABLE", "SHOW", "EXPLAIN");
            case DB2 -> Set.of("SELECT", "WITH", "VALUES");
            default -> Set.of("SELECT", "WITH");
        };
    }

    private static String describe(Set<String> words) {
        List<String> sorted = new ArrayList<>(words);
        sorted.sort((a, b) -> a.equals("SELECT") ? -1 : b.equals("SELECT") ? 1 : a.compareTo(b));
        if (sorted.size() == 1) return sorted.getFirst();
        return String.join(", ", sorted.subList(0, sorted.size() - 1)) + " or " + sorted.getLast();
    }

    private static boolean routine(DatabaseType engine, String name) {
        return matches(ROUTINES, name) || matches(ENGINE_ROUTINES.get(engine), name);
    }

    private static boolean matches(List<String> patterns, String name) {
        for (String p : patterns) {
            boolean hit = p.endsWith("*") ? name.startsWith(p.substring(0, p.length() - 1)) : name.equals(p);
            if (hit) return true;
        }
        return false;
    }

    /** {@code \r\n} and {@code \r} become {@code \n}; control characters are refused, a leading BOM dropped. */
    private static String normalize(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\r') {
                out.append('\n');
                if (i + 1 < sql.length() && sql.charAt(i + 1) == '\n') i++;
            } else if (c == BOM && i == 0) {
                continue;
            } else if (c != '\n'
                    && c != '\t'
                    && (Character.isISOControl(c) || c == LINE_SEPARATOR || c == PARAGRAPH_SEPARATOR)) {
                throw new Refused("The query contains a control character (code " + (int) c + "): remove it");
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ tokens

    private enum Kind {
        /** an unquoted word, upper case */
        WORD,
        /** a quoted name, upper case, without its quotes */
        NAME,
        STRING,
        SEMICOLON,
        /** a number, operator or other sign */
        OTHER
    }

    private record Token(Kind kind, String text, int start, int end) {
        boolean is(String sign) {
            return kind == Kind.OTHER && sign.equals(text);
        }
    }

    /** Tokens outside comments; refuses what could be read two ways. */
    private static List<Token> tokens(DatabaseType engine, String sql) {
        List<Token> out = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            char next = i + 1 < n ? sql.charAt(i + 1) : '\0';
            int start = i;
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && next == '-') {
                int eol = sql.indexOf('\n', i);
                i = eol < 0 ? n : eol + 1;
            } else if (c == '/' && next == '*') {
                i = blockComment(sql, i);
            } else if (c == ';') {
                i++;
                out.add(new Token(Kind.SEMICOLON, ";", start, i));
            } else if (c == '\'') {
                i = quoted(sql, i, '\'', false);
                out.add(new Token(Kind.STRING, null, start, i));
            } else if (c == '"') {
                i = quoted(sql, i, '"', false);
                out.add(new Token(Kind.NAME, unquote(sql.substring(start + 1, i - 1), "\"\"", "\""), start, i));
            } else if (c == '[' && engine == DatabaseType.SQLSERVER) {
                i = bracketed(sql, i);
                out.add(new Token(Kind.NAME, unquote(sql.substring(start + 1, i - 1), "]]", "]"), start, i));
            } else if (c == '$' && engine == DatabaseType.POSTGRESQL && dollarTag(sql, i) != null) {
                String tag = dollarTag(sql, i);
                i = closing(sql, i + tag.length(), tag, "a " + tag + " string");
                out.add(new Token(Kind.STRING, null, start, i));
            } else if (isDigit(c) || (c == '.' && isDigit(next))) {
                i = number(engine, sql, i);
                out.add(new Token(Kind.OTHER, sql.substring(start, i), start, i));
            } else if (isWordStart(engine, c)) {
                while (i < n && isWordPart(engine, sql.charAt(i))) i++;
                String word = sql.substring(start, i).toUpperCase(Locale.ROOT);
                if (i < n && sql.charAt(i) == '\'' && isStringPrefix(word)) {
                    // a prefixed string: E'..' (backslash escapes on PostgreSQL), N'..', q'[..]' (Oracle), X'..'
                    i = prefixedString(engine, sql, word, i);
                    out.add(new Token(Kind.STRING, null, start, i));
                } else if (word.equals("U") && i + 1 < n && sql.charAt(i) == '&' && sql.charAt(i + 1) == '\'') {
                    i = quoted(sql, i + 1, '\'', false);
                    out.add(new Token(Kind.STRING, null, start, i));
                } else {
                    out.add(new Token(Kind.WORD, word, start, i));
                }
            } else {
                i++;
                out.add(new Token(Kind.OTHER, String.valueOf(c), start, i));
            }
        }
        return out;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Letters and {@code _} start words everywhere; SQL Server and Db2 names may also start with @ or #. */
    private static boolean isWordStart(DatabaseType engine, char c) {
        if (Character.isLetter(c) || c == '_') return true;
        return (engine == DatabaseType.SQLSERVER || engine == DatabaseType.DB2) && (c == '@' || c == '#');
    }

    private static boolean isWordPart(DatabaseType engine, char c) {
        if (Character.isLetterOrDigit(c) || c == '_' || c == '$') return true;
        return switch (engine) {
            case ORACLE -> c == '#';
            case SQLSERVER, DB2 -> c == '#' || c == '@';
            default -> false;
        };
    }

    /**
     * {@code 12}, {@code 1.5}, {@code .5}, {@code 2E-3}; on SQL Server also {@code 0x1F}. A word may follow a
     * number directly ({@code 1E5EXEC} is a number and EXEC), so the number ends where the engine ends it.
     */
    private static int number(DatabaseType engine, String sql, int i) {
        int n = sql.length();
        if (engine == DatabaseType.SQLSERVER
                && sql.charAt(i) == '0'
                && i + 1 < n
                && (sql.charAt(i + 1) == 'x' || sql.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < n && Character.digit(sql.charAt(i), 16) >= 0 && sql.charAt(i) < 128) i++;
            return i;
        }
        while (i < n && isDigit(sql.charAt(i))) i++;
        if (i < n && sql.charAt(i) == '.') {
            i++;
            while (i < n && isDigit(sql.charAt(i))) i++;
        }
        if (i < n && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < n && (sql.charAt(j) == '+' || sql.charAt(j) == '-')) j++;
            if (j < n && isDigit(sql.charAt(j))) {
                i = j;
                while (i < n && isDigit(sql.charAt(i))) i++;
            }
        }
        return i;
    }

    private static boolean isStringPrefix(String word) {
        return switch (word) {
            case "E", "N", "Q", "NQ", "B", "X", "G", "BX", "GX", "UX" -> true;
            default -> false;
        };
    }

    private static int prefixedString(DatabaseType engine, String sql, String prefix, int quote) {
        if ((prefix.equals("Q") || prefix.equals("NQ")) && engine == DatabaseType.ORACLE) {
            // q'[...]': the character after the quote opens; its pair (or itself) and a quote close
            if (quote + 1 >= sql.length()) throw unterminated("a q'...' string");
            char open = sql.charAt(quote + 1);
            char close = switch (open) {
                case '[' -> ']';
                case '{' -> '}';
                case '(' -> ')';
                case '<' -> '>';
                default -> open;
            };
            return closing(sql, quote + 2, close + "'", "a q'...' string");
        }
        boolean backslashes = prefix.equals("E") && engine == DatabaseType.POSTGRESQL;
        return quoted(sql, quote, '\'', backslashes);
    }

    /** The end (exclusive) of a quoted string or name; a doubled quote is part of it. */
    private static int quoted(String sql, int open, char quote, boolean backslashes) {
        int i = open + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (backslashes && c == '\\') {
                i += 2;
            } else if (c == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) i += 2;
                else return i + 1;
            } else {
                i++;
            }
        }
        throw unterminated(quote == '"' ? "a quoted name" : "a string");
    }

    /** The end (exclusive) of a SQL Server {@code [name]}; {@code ]]} is a {@code ]} in it. */
    private static int bracketed(String sql, int open) {
        int i = open + 1;
        while (i < sql.length()) {
            if (sql.charAt(i) == ']') {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == ']') i += 2;
                else return i + 1;
            } else {
                i++;
            }
        }
        throw unterminated("a [name]");
    }

    private static String unquote(String inner, String doubled, String single) {
        return inner.replace(doubled, single).toUpperCase(Locale.ROOT);
    }

    private static int closing(String sql, int from, String close, String what) {
        int end = sql.indexOf(close, from);
        if (end < 0) throw unterminated(what);
        return end + close.length();
    }

    /**
     * {@code /* ... *}{@code /}. PostgreSQL and SQL Server nest these comments and Oracle does not, so a comment
     * inside a comment is refused rather than read one way or the other.
     */
    private static int blockComment(String sql, int open) {
        int i = open + 2;
        while (i < sql.length()) {
            if (sql.startsWith("*/", i)) return i + 2;
            if (sql.startsWith("/*", i)) {
                throw new Refused("A comment cannot contain another /* comment: remove the inner /*");
            }
            i++;
        }
        throw unterminated("a comment");
    }

    /** {@code $$} or {@code $tag$} at {@code i}, or null when the dollar sign is something else ({@code $1}). */
    private static String dollarTag(String sql, int i) {
        int j = i + 1;
        while (j < sql.length() && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) j++;
        if (j >= sql.length() || sql.charAt(j) != '$') return null;
        if (j > i + 1 && Character.isDigit(sql.charAt(i + 1))) return null;
        return sql.substring(i, j + 1);
    }

    private static Refused unterminated(String what) {
        return new Refused("The query has " + what + " that is never closed");
    }
}
