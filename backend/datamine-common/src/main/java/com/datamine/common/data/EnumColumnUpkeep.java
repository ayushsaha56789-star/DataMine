package com.datamine.common.data;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Keeps a service's enum columns open to values added by later versions. Hibernate stores an enum as an H2
 * {@code ENUM} column, or with a CHECK constraint listing the allowed values, as they were when it created the
 * table, and its schema update never changes an existing column: a value added later (a load mode, a permission, a
 * database type) would be refused by a database created by an earlier version. After start-up (the schema update
 * has run by then), H2 {@code ENUM} columns become {@code VARCHAR} and CHECK constraints that only list the allowed
 * values of one column are dropped; the services check those values themselves (they are Java enums). Only the
 * service's own schema is changed. Problems are logged, never thrown: the service still starts.
 */
public final class EnumColumnUpkeep implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(EnumColumnUpkeep.class);

    /** Wide enough for any enum constant name. */
    static final int VARCHAR_LENGTH = 64;

    private static final String ENUM_COLUMNS = """
            SELECT table_name, column_name FROM information_schema.columns
             WHERE table_schema = ? AND data_type = 'ENUM'
             ORDER BY table_name, column_name""";

    private static final String CHECKS = """
            SELECT tc.table_name, tc.constraint_name, cc.check_clause
              FROM information_schema.table_constraints tc
              JOIN information_schema.check_constraints cc
                ON cc.constraint_schema = tc.constraint_schema AND cc.constraint_name = tc.constraint_name
             WHERE tc.constraint_type = 'CHECK' AND tc.table_schema = ?
             ORDER BY tc.table_name, tc.constraint_name""";

    private static final Pattern LITERAL = Pattern.compile("'(?:[^']|'')*'");
    private static final Pattern CAST =
            Pattern.compile("::\\s*[A-Za-z_][A-Za-z_ ]*(\\(\\s*\\d+(\\s*,\\s*\\d+)?\\s*\\))?(\\[\\])?");
    private static final Pattern VALUE_LIST =
            Pattern.compile("\"?[A-Z_][A-Z0-9_$]*\"? (= ANY ARRAY #( , #)*|IN #( , #)*|= #)");

    private final DataSource dataSource;

    public EnumColumnUpkeep(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterSingletonsInstantiated() {
        run();
    }

    /** @return what was changed, one line per change */
    public List<String> run() {
        List<String> changes = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(true); // each change on its own: one that fails does not undo the others
            String schema = c.getSchema();
            if ("H2".equalsIgnoreCase(c.getMetaData().getDatabaseProductName())) widenEnums(c, schema, changes);
            dropValueLists(c, schema, changes);
        } catch (SQLException e) {
            log.warn("Could not check the enum columns: {}", e.getMessage());
        }
        changes.forEach(log::info);
        return changes;
    }

    private static void widenEnums(Connection c, String schema, List<String> changes) throws SQLException {
        List<String[]> columns = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(ENUM_COLUMNS)) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) columns.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        for (String[] column : columns) {
            String sql = "ALTER TABLE " + quote(column[0]) + " ALTER COLUMN " + quote(column[1])
                    + " SET DATA TYPE VARCHAR(" + VARCHAR_LENGTH + ")";
            if (execute(c, sql, column[0] + "." + column[1])) {
                changes.add("Column " + column[0] + "." + column[1] + " changed from ENUM to VARCHAR(" + VARCHAR_LENGTH
                        + "), so it accepts values added by later versions");
            }
        }
    }

    private static void dropValueLists(Connection c, String schema, List<String> changes) throws SQLException {
        List<String[]> checks = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(CHECKS)) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (isValueList(rs.getString(3))) {
                        checks.add(new String[] {rs.getString(1), rs.getString(2), rs.getString(3)});
                    }
                }
            }
        }
        for (String[] check : checks) {
            if (execute(c, "ALTER TABLE " + quote(check[0]) + " DROP CONSTRAINT " + quote(check[1]), check[1])) {
                changes.add("Check constraint " + check[1] + " on " + check[0] + " dropped (" + check[2]
                        + "), so the column accepts values added by later versions");
            }
        }
    }

    /**
     * Whether a CHECK clause only lists the values one column may take, as Hibernate writes it for an enum: H2 shows
     * {@code "STATUS" IN('A', 'B')}, PostgreSQL {@code ((status)::text = ANY ((ARRAY['A'::character varying,
     * 'B'::character varying])::text[]))}.
     */
    static boolean isValueList(String clause) {
        if (clause == null || clause.isBlank()) return false;
        String s = LITERAL.matcher(clause).replaceAll(" # "); // # cannot be part of an identifier
        s = CAST.matcher(s).replaceAll(" ");
        s = s.replaceAll("[()\\[\\]]", " ").replaceAll("\\s*,\\s*", " , ");
        s = s.replaceAll("\\s+", " ").trim().toUpperCase(Locale.ROOT);
        return VALUE_LIST.matcher(s).matches();
    }

    private static boolean execute(Connection c, String sql, String what) {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
            return true;
        } catch (SQLException e) {
            log.warn("Could not open {} to new values: {}", what, e.getMessage());
            return false;
        }
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
