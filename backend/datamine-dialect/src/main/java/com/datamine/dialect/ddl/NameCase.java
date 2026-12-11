package com.datamine.dialect.ddl;

/**
 * How source names are spelled on the target. TARGET_DEFAULT uses the target's natural case (UPPER for Oracle/Db2,
 * lower for PostgreSQL, unchanged for SQL Server) so tables can be queried without quotes.
 */
public enum NameCase {
    TARGET_DEFAULT,
    PRESERVE,
    UPPER,
    LOWER
}
