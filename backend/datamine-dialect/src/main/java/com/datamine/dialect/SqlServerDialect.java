package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;

import java.sql.Types;
import java.util.List;
import java.util.Set;

/** Microsoft SQL Server 2016+ / Azure SQL. */
public class SqlServerDialect extends Dialect {

    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "SYS",
            "INFORMATION_SCHEMA",
            "GUEST",
            "DB_OWNER",
            "DB_ACCESSADMIN",
            "DB_SECURITYADMIN",
            "DB_DDLADMIN",
            "DB_BACKUPOPERATOR",
            "DB_DATAREADER",
            "DB_DATAWRITER",
            "DB_DENYDATAREADER",
            "DB_DENYDATAWRITER");

    @Override
    public DatabaseType type() {
        return DatabaseType.SQLSERVER;
    }

    @Override
    public IdentifierCase identifierCase() {
        return IdentifierCase.PRESERVE;
    }

    @Override
    public int maxIdentifierLength() {
        return 128;
    }

    @Override
    public String testQuery() {
        return "SELECT 1";
    }

    @Override
    public boolean usesCatalog() {
        return true;
    }

    @Override
    public boolean isSystemSchema(String schema) {
        return schema == null || SYSTEM_SCHEMAS.contains(upper(schema));
    }

    @Override
    public String defaultSchema(String username) {
        return "dbo";
    }

    @Override
    public String quote(String identifier) {
        return "[" + identifier.replace("]", "]]") + "]";
    }

    @Override
    public String indexName(String schema, String index) {
        return quote(index);
    }

    // ------------------------------------------------------------------ types

    @Override
    public CanonicalType toCanonical(ColumnMeta c) {
        String t = c.baseTypeName();
        Integer size = c.size();
        Integer scale = c.scale();
        CanonicalType ct = switch (t) {
            case "BIT" -> CanonicalType.of(CanonicalKind.BOOLEAN);
            case "TINYINT" -> CanonicalType.of(CanonicalKind.TINYINT);
            case "SMALLINT" -> CanonicalType.of(CanonicalKind.SMALLINT);
            case "INT" -> CanonicalType.of(CanonicalKind.INTEGER);
            case "BIGINT" -> CanonicalType.of(CanonicalKind.BIGINT);
            case "DECIMAL", "NUMERIC" -> CanonicalType.decimal(size, scale);
            case "MONEY" -> CanonicalType.decimal(19, 4);
            case "SMALLMONEY" -> CanonicalType.decimal(10, 4);
            case "FLOAT" ->
                size != null && size <= 24
                        ? CanonicalType.of(CanonicalKind.REAL)
                        : CanonicalType.of(CanonicalKind.DOUBLE);
            case "REAL" -> CanonicalType.of(CanonicalKind.REAL);
            case "CHAR" -> CanonicalType.sized(CanonicalKind.CHAR, size);
            case "VARCHAR" ->
                isMax(size, 8000)
                        ? CanonicalType.of(CanonicalKind.CLOB)
                        : CanonicalType.sized(CanonicalKind.VARCHAR, size);
            case "TEXT" -> CanonicalType.of(CanonicalKind.CLOB);
            case "NCHAR" -> CanonicalType.sized(CanonicalKind.NCHAR, size);
            case "NVARCHAR" ->
                isMax(size, 4000)
                        ? CanonicalType.of(CanonicalKind.NCLOB)
                        : CanonicalType.sized(CanonicalKind.NVARCHAR, size);
            case "NTEXT" -> CanonicalType.of(CanonicalKind.NCLOB);
            case "SYSNAME" -> CanonicalType.sized(CanonicalKind.NVARCHAR, 128);
            case "BINARY" -> CanonicalType.sized(CanonicalKind.BINARY, size);
            case "VARBINARY" ->
                isMax(size, 8000)
                        ? CanonicalType.of(CanonicalKind.BLOB)
                        : CanonicalType.sized(CanonicalKind.VARBINARY, size);
            case "IMAGE" -> CanonicalType.of(CanonicalKind.BLOB);
            case "DATE" -> CanonicalType.of(CanonicalKind.DATE);
            case "TIME" -> CanonicalType.temporal(CanonicalKind.TIME, scale == null ? 7 : scale);
            case "DATETIME" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, 3);
            case "DATETIME2" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, scale == null ? 7 : scale);
            case "SMALLDATETIME" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, 0);
            case "DATETIMEOFFSET" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP_TZ, scale == null ? 7 : scale);
            case "UNIQUEIDENTIFIER" -> CanonicalType.of(CanonicalKind.UUID);
            case "XML" -> CanonicalType.of(CanonicalKind.XML).asText(null);
            case "JSON" -> CanonicalType.of(CanonicalKind.JSON).asText(null);
            case "SQL_VARIANT" ->
                CanonicalType.sized(CanonicalKind.NVARCHAR, 4000).asText("sql_variant is copied as text");
            case "HIERARCHYID" ->
                CanonicalType.sized(CanonicalKind.NVARCHAR, 4000).asText("hierarchyid is copied as text");
            case "GEOMETRY", "GEOGRAPHY" ->
                CanonicalType.of(CanonicalKind.NCLOB).asText(t.toLowerCase() + " is copied as WKT text");
            case "TIMESTAMP", "ROWVERSION" ->
                CanonicalType.sized(CanonicalKind.BINARY, 8).withNote("rowversion is copied as plain binary(8)");
            case "VECTOR" -> CanonicalType.of(CanonicalKind.NCLOB).asText("vector is copied as text");
            default -> null;
        };
        return ct == null ? byJdbcType(c) : ct.from(type(), t);
    }

    private static boolean isMax(Integer size, int limit) {
        return size == null || size <= 0 || size > limit;
    }

    @Override
    public MappedType fromCanonical(CanonicalType ct) {
        Integer n = ct.length();
        boolean nativeText = ct.origin() == DatabaseType.SQLSERVER;
        return switch (ct.kind()) {
            case BOOLEAN -> MappedType.exact("BIT", ct);
            case TINYINT -> MappedType.exact(ct.origin() == DatabaseType.SQLSERVER ? "TINYINT" : "SMALLINT", ct);
            case SMALLINT -> MappedType.exact("SMALLINT", ct);
            case INTEGER -> MappedType.exact("INT", ct);
            case BIGINT -> MappedType.exact("BIGINT", ct);
            case DECIMAL -> {
                if (ct.precision() == null) {
                    yield MappedType.lossy("DECIMAL(38,10)", ct, "Unbounded numeric mapped to DECIMAL(38,10)");
                }
                int s = ct.scale() == null ? 0 : Math.max(ct.scale(), 0);
                if (ct.precision() > 38) {
                    yield MappedType.lossy(
                            "DECIMAL(38," + Math.min(s, 38) + ")", ct, "Precision above 38 digits is not supported");
                }
                yield MappedType.exact("DECIMAL(" + ct.precision() + "," + Math.min(s, ct.precision()) + ")", ct);
            }
            case REAL -> MappedType.exact("REAL", ct);
            case DOUBLE -> MappedType.exact("FLOAT(53)", ct);
            case CHAR ->
                nativeText
                        ? (n == null || n <= 8000
                                ? MappedType.exact("CHAR(" + orDefault(n, 1) + ")", ct)
                                : MappedType.exact("VARCHAR(MAX)", ct))
                        : (n == null || n <= 4000
                                ? MappedType.noted(
                                        "NCHAR(" + orDefault(n, 1) + ")", ct, "Unicode type keeps non-Latin text")
                                : MappedType.exact("NVARCHAR(MAX)", ct));
            case VARCHAR ->
                nativeText
                        ? (n != null && n <= 8000
                                ? MappedType.exact("VARCHAR(" + n + ")", ct)
                                : MappedType.exact("VARCHAR(MAX)", ct))
                        : (n != null && n <= 4000
                                ? MappedType.noted("NVARCHAR(" + n + ")", ct, "Unicode type keeps non-Latin text")
                                : MappedType.noted("NVARCHAR(MAX)", ct, "Unicode type keeps non-Latin text"));
            case NCHAR ->
                n == null || n <= 4000
                        ? MappedType.exact("NCHAR(" + orDefault(n, 1) + ")", ct)
                        : MappedType.exact("NVARCHAR(MAX)", ct);
            case NVARCHAR ->
                n != null && n <= 4000
                        ? MappedType.exact("NVARCHAR(" + n + ")", ct)
                        : MappedType.exact("NVARCHAR(MAX)", ct);
            case CLOB -> nativeText ? MappedType.exact("VARCHAR(MAX)", ct) : MappedType.exact("NVARCHAR(MAX)", ct);
            case NCLOB -> MappedType.exact("NVARCHAR(MAX)", ct);
            case BINARY ->
                n != null && n <= 8000
                        ? MappedType.exact("BINARY(" + n + ")", ct)
                        : MappedType.exact("VARBINARY(MAX)", ct);
            case VARBINARY ->
                n != null && n <= 8000
                        ? MappedType.exact("VARBINARY(" + n + ")", ct)
                        : MappedType.exact("VARBINARY(MAX)", ct);
            case BLOB -> MappedType.exact("VARBINARY(MAX)", ct);
            case DATE -> MappedType.exact("DATE", ct);
            case TIME -> MappedType.exact("TIME(" + Math.min(orDefault(ct.precision(), 7), 7) + ")", ct);
            case TIMESTAMP -> {
                int p = orDefault(ct.precision(), 7);
                yield p > 7
                        ? MappedType.lossy("DATETIME2(7)", ct, "Fractional seconds beyond 7 digits are rounded")
                        : MappedType.exact("DATETIME2(" + p + ")", ct);
            }
            case TIMESTAMP_TZ ->
                MappedType.exact("DATETIMEOFFSET(" + Math.min(orDefault(ct.precision(), 7), 7) + ")", ct);
            case UUID -> MappedType.exact("UNIQUEIDENTIFIER", ct);
            case JSON -> MappedType.noted("NVARCHAR(MAX)", ct, "JSON stored as NVARCHAR(MAX)");
            case XML -> MappedType.exact("XML", ct);
        };
    }

    @Override
    protected String textCast(String expression, ColumnMeta column) {
        String t = column.baseTypeName();
        if (t.equals("HIERARCHYID") || t.equals("GEOMETRY") || t.equals("GEOGRAPHY")) return expression + ".ToString()";
        return "CONVERT(NVARCHAR(MAX), " + expression + ")";
    }

    @Override
    public List<SampleType> sampleTypes() {
        return List.of(
                SampleType.of("bit", Types.BIT, "bit", 1, null),
                SampleType.of("tinyint", Types.TINYINT, "tinyint", 3, 0),
                SampleType.of("smallint", Types.SMALLINT, "smallint", 5, 0),
                SampleType.of("int", Types.INTEGER, "int", 10, 0),
                SampleType.of("int identity", Types.INTEGER, "int identity", 10, 0),
                SampleType.of("bigint", Types.BIGINT, "bigint", 19, 0),
                SampleType.of("decimal(18,2)", Types.DECIMAL, "decimal", 18, 2),
                SampleType.of("numeric(38,0)", Types.NUMERIC, "numeric", 38, 0),
                SampleType.of("money", Types.DECIMAL, "money", 19, 4),
                SampleType.of("real", Types.REAL, "real", 24, null),
                SampleType.of("float", Types.DOUBLE, "float", 53, null),
                SampleType.of("char(10)", Types.CHAR, "char", 10, null),
                SampleType.of("varchar(255)", Types.VARCHAR, "varchar", 255, null),
                SampleType.of("varchar(max)", Types.VARCHAR, "varchar", 2147483647, null),
                SampleType.of("text", Types.LONGVARCHAR, "text", 2147483647, null),
                SampleType.of("nchar(10)", Types.NCHAR, "nchar", 10, null),
                SampleType.of("nvarchar(100)", Types.NVARCHAR, "nvarchar", 100, null),
                SampleType.of("nvarchar(max)", Types.NVARCHAR, "nvarchar", 1073741823, null),
                SampleType.of("binary(16)", Types.BINARY, "binary", 16, null),
                SampleType.of("varbinary(max)", Types.VARBINARY, "varbinary", 2147483647, null),
                SampleType.of("image", Types.LONGVARBINARY, "image", 2147483647, null),
                SampleType.of("date", Types.DATE, "date", 10, null),
                SampleType.of("time(7)", Types.TIME, "time", 16, 7),
                SampleType.of("datetime", Types.TIMESTAMP, "datetime", 23, 3),
                SampleType.of("datetime2(7)", Types.TIMESTAMP, "datetime2", 27, 7),
                SampleType.of("smalldatetime", Types.TIMESTAMP, "smalldatetime", 16, 0),
                SampleType.of("datetimeoffset(7)", -155, "datetimeoffset", 34, 7),
                SampleType.of("uniqueidentifier", Types.CHAR, "uniqueidentifier", 36, null),
                SampleType.of("xml", Types.SQLXML, "xml", null, null),
                SampleType.of("sql_variant", -150, "sql_variant", 8000, null),
                SampleType.of("hierarchyid", Types.VARBINARY, "hierarchyid", 892, null),
                SampleType.of("geography", Types.VARBINARY, "geography", null, null),
                SampleType.of("rowversion", Types.BINARY, "timestamp", 8, null));
    }

    // ------------------------------------------------------------------ DDL & SQL

    @Override
    public String identityClause() {
        return "IDENTITY(1,1)";
    }

    @Override
    public String addColumn(String qualifiedTable, String columnDefinition) {
        return "ALTER TABLE " + qualifiedTable + " ADD " + columnDefinition;
    }

    @Override
    public String countExpression() {
        return "COUNT_BIG(*)";
    }

    @Override
    public String limitPrefix(Integer limit) {
        return limit == null ? "" : "TOP (" + limit + ") ";
    }

    @Override
    public String limitSuffix(Integer limit) {
        return "";
    }

    @Override
    public List<String> resetIdentity(
            String qualifiedTable, String schema, String table, String column, long nextValue) {
        String name = (schema == null || schema.isBlank() ? "" : quote(schema) + ".") + quote(table);
        return List.of("DBCC CHECKIDENT ('" + name.replace("'", "''") + "')");
    }

    @Override
    public String identityInsert(String qualifiedTable, boolean on) {
        return "SET IDENTITY_INSERT " + qualifiedTable + (on ? " ON" : " OFF");
    }

    @Override
    public String booleanLiteral(boolean value) {
        return value ? "1" : "0";
    }

    @Override
    public String currentTimestamp() {
        return "SYSDATETIME()";
    }

    @Override
    public String currentDate() {
        return "CAST(GETDATE() AS DATE)";
    }

    @Override
    public boolean supportsBoolean() {
        return false;
    }
}
