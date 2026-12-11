package com.datamine.dialect;

import java.util.Locale;

/** The database engines DataMine can read from and write to. */
public enum DatabaseType {
    ORACLE(
            "Oracle Database",
            1521,
            "oracle.jdbc.OracleDriver",
            "Service name / SID",
            "FREEPDB1",
            "Usually the user name in UPPER CASE",
            "jdbc:oracle:thin:@//{host}:{port}/{database}"),
    SQLSERVER(
            "Microsoft SQL Server",
            1433,
            "com.microsoft.sqlserver.jdbc.SQLServerDriver",
            "Database",
            "master",
            "Usually dbo",
            "jdbc:sqlserver://{host}:{port};databaseName={database}"),
    POSTGRESQL(
            "PostgreSQL",
            5432,
            "org.postgresql.Driver",
            "Database",
            "postgres",
            "Usually public",
            "jdbc:postgresql://{host}:{port}/{database}"),
    DB2(
            "IBM Db2",
            50000,
            "com.ibm.db2.jcc.DB2Driver",
            "Database",
            "SAMPLE",
            "Usually the user name in UPPER CASE",
            "jdbc:db2://{host}:{port}/{database}");

    private final String label;
    private final int defaultPort;
    private final String driverClass;
    private final String databaseLabel;
    private final String defaultDatabase;
    private final String defaultSchemaHint;
    private final String urlTemplate;

    DatabaseType(
            String label,
            int defaultPort,
            String driverClass,
            String databaseLabel,
            String defaultDatabase,
            String defaultSchemaHint,
            String urlTemplate) {
        this.label = label;
        this.defaultPort = defaultPort;
        this.driverClass = driverClass;
        this.databaseLabel = databaseLabel;
        this.defaultDatabase = defaultDatabase;
        this.defaultSchemaHint = defaultSchemaHint;
        this.urlTemplate = urlTemplate;
    }

    public String label() {
        return label;
    }

    public int defaultPort() {
        return defaultPort;
    }

    public String driverClass() {
        return driverClass;
    }

    public String databaseLabel() {
        return databaseLabel;
    }

    public String defaultDatabase() {
        return defaultDatabase;
    }

    public String defaultSchemaHint() {
        return defaultSchemaHint;
    }

    public String urlTemplate() {
        return urlTemplate;
    }

    /** Detects the engine from {@link java.sql.DatabaseMetaData#getDatabaseProductName()}. */
    public static DatabaseType fromProductName(String productName) {
        String p = productName == null ? "" : productName.toLowerCase(Locale.ROOT);
        if (p.contains("oracle")) return ORACLE;
        if (p.contains("sql server")) return SQLSERVER;
        if (p.contains("postgres")) return POSTGRESQL;
        if (p.contains("db2")) return DB2;
        throw new IllegalArgumentException("Unsupported database product: " + productName);
    }

    public static DatabaseType parse(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Database type is required");
        String v = value.trim().toUpperCase(Locale.ROOT).replace(" ", "").replace("_", "");
        return switch (v) {
            case "ORACLE" -> ORACLE;
            case "SQLSERVER", "MSSQL", "MSSQLSERVER" -> SQLSERVER;
            case "POSTGRESQL", "POSTGRES", "PG" -> POSTGRESQL;
            case "DB2", "IBMDB2" -> DB2;
            default -> throw new IllegalArgumentException("Unsupported database type: " + value);
        };
    }
}
