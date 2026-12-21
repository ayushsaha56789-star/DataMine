package com.datamine.common.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

class OpenEnumColumnsTest {

    @Test
    void recognisesChecksThatOnlyListValues() {
        assertThat(OpenEnumColumns.isValueList("\"STATUS\" IN('DRAFT', 'RUNNING')"))
                .isTrue();
        assertThat(
                        OpenEnumColumns.isValueList(
                                "((status)::text = ANY ((ARRAY['DRAFT'::character varying, 'RUNNING'::character varying])::text[]))"))
                .isTrue();
        assertThat(OpenEnumColumns.isValueList("((status)::text = 'DRAFT'::text)"))
                .isTrue();
        assertThat(OpenEnumColumns.isValueList("(kind IN ('it''s', 'b,c'))")).isTrue();

        assertThat(OpenEnumColumns.isValueList("\"AMOUNT\" >= 0")).isFalse();
        assertThat(OpenEnumColumns.isValueList("(amount >= 0)")).isFalse();
        assertThat(OpenEnumColumns.isValueList("status IS NOT NULL")).isFalse();
        assertThat(OpenEnumColumns.isValueList("(\"A\" IN('x', 'y')) AND (\"B\" > 1)"))
                .isFalse();
        assertThat(OpenEnumColumns.isValueList("length(name) > 0")).isFalse();
        assertThat(OpenEnumColumns.isValueList("(a = l)")).isFalse();
        assertThat(OpenEnumColumns.isValueList(null)).isFalse();
    }

    /** What Hibernate creates on H2 for an enum is a native ENUM column, refusing values added later. */
    @Test
    void h2EnumColumnsBecomeVarcharKeepingTheirValues() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:upkeep" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement()) {
            st.execute("CREATE TABLE migration (id BIGINT PRIMARY KEY, load_mode ENUM('APPEND', 'TRUNCATE_INSERT'),"
                    + " status ENUM('DRAFT', 'RUNNING') NOT NULL, kind VARCHAR(20) CHECK (kind IN ('A', 'B')),"
                    + " amount INT CHECK (amount >= 0))");
            st.execute("INSERT INTO migration VALUES (1, 'APPEND', 'RUNNING', 'A', 1)");
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (2, 'UPSERT', 'DRAFT', 'A', 1)"))
                    .isInstanceOf(SQLException.class);

            List<String> changes = OpenEnumColumns.run(c);

            assertThat(changes).hasSize(3);
            st.execute("INSERT INTO migration VALUES (2, 'UPSERT', 'SCHEDULED', 'C', 1)");
            try (ResultSet rs = st.executeQuery("SELECT load_mode, status, kind FROM migration WHERE id = 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("APPEND");
                assertThat(rs.getString(2)).isEqualTo("RUNNING");
                assertThat(rs.getString(3)).isEqualTo("A");
            }
            // other rules stay
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (3, 'APPEND', NULL, 'A', 1)"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (4, 'APPEND', 'DRAFT', 'A', -1)"))
                    .isInstanceOf(SQLException.class);
            assertThat(OpenEnumColumns.run(c)).isEmpty();
        }
    }

    /** As a numbered migration it runs once: a change that fails stops it with the reason. */
    @Test
    void aChangeThatFailsStopsTheMigration() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:upkeep" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement()) {
            String tooLong = "R".repeat(OpenEnumColumns.VARCHAR_LENGTH + 1);
            st.execute("CREATE TABLE migration (id BIGINT PRIMARY KEY, status ENUM('DRAFT', '" + tooLong + "'))");
            st.execute("INSERT INTO migration VALUES (1, '" + tooLong + "')");

            assertThatThrownBy(() -> OpenEnumColumns.run(c)).isInstanceOf(SQLException.class);
        }
    }

    /** What Hibernate creates on PostgreSQL for an enum is a CHECK constraint listing the values. */
    @Test
    @EnabledIfEnvironmentVariable(named = "DATAMINE_IT_PG_HOST", matches = ".+")
    void postgresChecksListingValuesAreDropped() throws Exception {
        String schema = "upkeep_test";
        try (Connection c = postgres(null).getConnection();
                Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            st.execute("CREATE SCHEMA " + schema);
        }
        PGSimpleDataSource ds = postgres(schema);
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement()) {
            st.execute("CREATE TABLE migration (id bigint PRIMARY KEY, load_mode varchar(20)"
                    + " CHECK (load_mode IN ('APPEND', 'TRUNCATE_INSERT')), status varchar(20) NOT NULL"
                    + " CHECK (status IN ('DRAFT')), amount int CHECK (amount >= 0))");
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (1, 'UPSERT', 'DRAFT', 1)"))
                    .isInstanceOf(SQLException.class);

            List<String> changes = OpenEnumColumns.run(c);

            assertThat(changes).hasSize(2);
            st.execute("INSERT INTO migration VALUES (1, 'UPSERT', 'RUNNING', 1)");
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (2, 'APPEND', 'DRAFT', -1)"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.execute("INSERT INTO migration VALUES (3, 'APPEND', NULL, 1)"))
                    .isInstanceOf(SQLException.class);
            assertThat(OpenEnumColumns.run(c)).isEmpty();
        } finally {
            try (Connection c = postgres(null).getConnection();
                    Statement st = c.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    private static PGSimpleDataSource postgres(String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {System.getenv("DATAMINE_IT_PG_HOST")});
        ds.setPortNumbers(new int[] {Integer.parseInt(System.getenv().getOrDefault("DATAMINE_IT_PG_PORT", "5432"))});
        ds.setDatabaseName(System.getenv().getOrDefault("DATAMINE_IT_PG_DB", "sample"));
        ds.setUser(System.getenv().getOrDefault("DATAMINE_IT_PG_USER", "datamine"));
        ds.setPassword(System.getenv().getOrDefault("DATAMINE_IT_PG_PASSWORD", ""));
        if (schema != null) ds.setCurrentSchema(schema);
        return ds;
    }
}
