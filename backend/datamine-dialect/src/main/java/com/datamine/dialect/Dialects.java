package com.datamine.dialect;

import java.util.EnumMap;
import java.util.Map;

/** Registry of the built-in dialects. */
public final class Dialects {

    private static final Map<DatabaseType, Dialect> DIALECTS = new EnumMap<>(DatabaseType.class);

    static {
        DIALECTS.put(DatabaseType.ORACLE, new OracleDialect());
        DIALECTS.put(DatabaseType.SQLSERVER, new SqlServerDialect());
        DIALECTS.put(DatabaseType.POSTGRESQL, new PostgresDialect());
        DIALECTS.put(DatabaseType.DB2, new Db2Dialect());
    }

    private Dialects() {}

    public static Dialect of(DatabaseType type) {
        Dialect dialect = DIALECTS.get(type);
        if (dialect == null) throw new IllegalArgumentException("No dialect for " + type);
        return dialect;
    }
}
