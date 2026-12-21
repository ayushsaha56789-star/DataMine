package com.datamine.common.data;

import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * Flyway migration 1.1 of every service: opens the enum columns of a database made by DataMine 1.0 to values added
 * later. Hibernate created an enum there as an H2 {@code ENUM} column, or with a CHECK constraint listing the values
 * (PostgreSQL), as they were at that time, so a value added later (a load mode, a permission, a database type) was
 * refused. H2 {@code ENUM} columns become {@code VARCHAR}, and CHECK constraints that only list the values of one
 * column are dropped; the services check those values themselves (they are Java enums), and every enum column is
 * mapped as text since 1.2.
 *
 * <p>A database that V1 created has no such columns, so this changes nothing there. DataMine 1.1 did the same at
 * every start; as a numbered migration it runs once, and a change that fails stops the migration with the reason
 * instead of leaving a column that refuses values. Only the service's own schema is changed.
 */
public final class OpenEnumColumns implements JavaMigration {

    private static final Logger log = LoggerFactory.getLogger(OpenEnumColumns.class);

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

    @Override
    public MigrationVersion getVersion() {
        return MigrationVersion.fromVersion("1.1");
    }

    @Override
    public String getDescription() {
        return "open enum columns of 1.0 databases";
    }

    @Override
    public Integer getChecksum() {
        return null;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        run(context.getConnection()).forEach(log::info);
    }

    /** @return what was changed, one line per change */
    static List<String> run(Connection c) throws SQLException {
        List<String> changes = new ArrayList<>();
        String schema = c.getSchema();
        if ("H2".equalsIgnoreCase(c.getMetaData().getDatabaseProductName())) widenEnums(c, schema, changes);
        dropValueLists(c, schema, changes);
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
            execute(
                    c,
                    "ALTER TABLE " + quote(column[0]) + " ALTER COLUMN " + quote(column[1]) + " SET DATA TYPE VARCHAR("
                            + VARCHAR_LENGTH + ")");
            changes.add("Column " + column[0] + "." + column[1] + " changed from ENUM to VARCHAR(" + VARCHAR_LENGTH
                    + "), so it accepts values added by later versions");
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
            execute(c, "ALTER TABLE " + quote(check[0]) + " DROP CONSTRAINT " + quote(check[1]));
            changes.add("Check constraint " + check[1] + " on " + check[0] + " dropped (" + check[2]
                    + "), so the column accepts values added by later versions");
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

    private static void execute(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
