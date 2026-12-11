package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.IndexMeta;
import com.datamine.dialect.model.PrimaryKeyMeta;
import com.datamine.dialect.model.TableMeta;

import java.sql.Types;
import java.util.List;

/** Shared fixtures: an Oracle-style EMPLOYEES table. */
final class TestTables {

    private TestTables() {}

    static ColumnMeta col(
            String name,
            int pos,
            int jdbcType,
            String typeName,
            Integer size,
            Integer scale,
            boolean nullable,
            String def,
            boolean identity) {
        return new ColumnMeta(name, pos, jdbcType, typeName, size, scale, nullable, def, identity, null);
    }

    static TableMeta oracleEmployees() {
        return new TableMeta(
                "HR",
                "EMPLOYEES",
                "TABLE",
                null,
                List.of(
                        col("ID", 1, Types.NUMERIC, "NUMBER", 10, 0, false, null, true),
                        col("FIRST_NAME", 2, Types.VARCHAR, "VARCHAR2", 50, null, true, null, false),
                        col("LAST_NAME", 3, Types.VARCHAR, "VARCHAR2", 100, null, false, "'unknown'", false),
                        col("EMAIL", 4, Types.VARCHAR, "VARCHAR2", 200, null, true, null, false),
                        col("SALARY", 5, Types.NUMERIC, "NUMBER", 10, 2, true, "0", false),
                        col("ACTIVE_FLAG", 6, Types.CHAR, "CHAR", 1, null, true, "'Y'", false),
                        col("HIRED", 7, Types.TIMESTAMP, "DATE", 7, null, true, "SYSDATE", false),
                        col("NOTES", 8, Types.CLOB, "CLOB", null, null, true, null, false),
                        col("DEPT_ID", 9, Types.NUMERIC, "NUMBER", 6, 0, true, null, false)),
                new PrimaryKeyMeta("PK_EMPLOYEES", List.of("ID")),
                List.of(
                        new IndexMeta("PK_EMPLOYEES", true, List.of("ID"), List.of(false)),
                        new IndexMeta("IX_EMP_NAME", false, List.of("LAST_NAME", "FIRST_NAME"), List.of(false, false)),
                        new IndexMeta("UX_EMP_EMAIL", true, List.of("EMAIL"), List.of(false)),
                        new IndexMeta("IX_EMP_NOTES", false, List.of("NOTES"), List.of(false))),
                List.of(new ForeignKeyMeta(
                        "FK_EMP_DEPT", List.of("DEPT_ID"), "HR", "DEPARTMENTS", List.of("ID"), "SET_NULL")));
    }
}
