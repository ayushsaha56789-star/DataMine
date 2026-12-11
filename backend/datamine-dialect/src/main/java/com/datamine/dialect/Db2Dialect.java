package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;

import java.sql.Types;
import java.util.List;
import java.util.Set;

/** IBM Db2 for Linux, UNIX and Windows 11.1+ (Unicode database assumed for GRAPHIC types). */
public class Db2Dialect extends Dialect {

    private static final Set<String> SYSTEM_SCHEMAS = Set.of("NULLID", "SQLJ", "IBM_RTMON", "DB2GSE", "SYSTOOLS");

    @Override
    public DatabaseType type() {
        return DatabaseType.DB2;
    }

    @Override
    public IdentifierCase identifierCase() {
        return IdentifierCase.UPPER;
    }

    @Override
    public int maxIdentifierLength() {
        return 128;
    }

    @Override
    public String testQuery() {
        return "SELECT 1 FROM SYSIBM.SYSDUMMY1";
    }

    @Override
    public boolean isSystemSchema(String schema) {
        String s = upper(schema);
        return s == null || s.startsWith("SYS") || SYSTEM_SCHEMAS.contains(s);
    }

    @Override
    public String defaultSchema(String username) {
        return upper(username);
    }

    // ------------------------------------------------------------------ types

    @Override
    public CanonicalType toCanonical(ColumnMeta c) {
        String t = c.baseTypeName();
        Integer size = c.size();
        Integer scale = c.scale();
        CanonicalType ct = switch (t) {
            case "SMALLINT" -> CanonicalType.of(CanonicalKind.SMALLINT);
            case "INTEGER", "INT" -> CanonicalType.of(CanonicalKind.INTEGER);
            case "BIGINT" -> CanonicalType.of(CanonicalKind.BIGINT);
            case "DECIMAL", "NUMERIC" -> CanonicalType.decimal(size, scale);
            case "DECFLOAT" ->
                CanonicalType.decimal(null, null).withNote("DECFLOAT is treated as an unbounded decimal");
            case "REAL" -> CanonicalType.of(CanonicalKind.REAL);
            case "DOUBLE", "FLOAT" -> CanonicalType.of(CanonicalKind.DOUBLE);
            case "CHAR", "CHARACTER" -> CanonicalType.sized(CanonicalKind.CHAR, size);
            case "VARCHAR" -> CanonicalType.sized(CanonicalKind.VARCHAR, size);
            case "LONG VARCHAR", "CLOB" -> CanonicalType.of(CanonicalKind.CLOB);
            case "GRAPHIC" -> CanonicalType.sized(CanonicalKind.NCHAR, size);
            case "VARGRAPHIC" -> CanonicalType.sized(CanonicalKind.NVARCHAR, size);
            case "LONG VARGRAPHIC", "DBCLOB" -> CanonicalType.of(CanonicalKind.NCLOB);
            case "CHAR FOR BIT DATA", "BINARY" -> CanonicalType.sized(CanonicalKind.BINARY, size);
            case "VARCHAR FOR BIT DATA", "VARBINARY" -> CanonicalType.sized(CanonicalKind.VARBINARY, size);
            case "LONG VARCHAR FOR BIT DATA", "BLOB" -> CanonicalType.of(CanonicalKind.BLOB);
            case "DATE" -> CanonicalType.of(CanonicalKind.DATE);
            case "TIME" -> CanonicalType.temporal(CanonicalKind.TIME, 0);
            case "TIMESTAMP" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, scale == null ? 6 : scale);
            case "XML" -> CanonicalType.of(CanonicalKind.XML).asText(null);
            case "BOOLEAN" -> CanonicalType.of(CanonicalKind.BOOLEAN);
            default -> null;
        };
        if (ct != null) return ct.from(type(), t);
        if (c.jdbcType() == Types.OTHER || c.jdbcType() == Types.STRUCT || c.jdbcType() == Types.DISTINCT) {
            return CanonicalType.sized(CanonicalKind.VARCHAR, 1)
                    .asText("User-defined type " + c.typeName() + " is not supported; values are copied as NULL")
                    .from(type(), t);
        }
        return byJdbcType(c);
    }

    @Override
    public MappedType fromCanonical(CanonicalType ct) {
        Integer n = ct.length();
        return switch (ct.kind()) {
            case BOOLEAN -> MappedType.noted("BOOLEAN", ct, "Needs Db2 11.1 or later");
            case TINYINT, SMALLINT -> MappedType.exact("SMALLINT", ct);
            case INTEGER -> MappedType.exact("INTEGER", ct);
            case BIGINT -> MappedType.exact("BIGINT", ct);
            case DECIMAL -> {
                if (ct.precision() == null)
                    yield MappedType.noted("DECFLOAT(34)", ct, "Unbounded numeric mapped to DECFLOAT(34)");
                if (ct.precision() > 34)
                    yield MappedType.lossy("DECFLOAT(34)", ct, "Precision above 34 digits is rounded");
                if (ct.precision() > 31)
                    yield MappedType.noted(
                            "DECFLOAT(34)", ct, "DECIMAL is limited to 31 digits, so DECFLOAT(34) is used");
                int s = ct.scale() == null ? 0 : Math.max(ct.scale(), 0);
                yield MappedType.exact("DECIMAL(" + ct.precision() + "," + Math.min(s, ct.precision()) + ")", ct);
            }
            case REAL -> MappedType.exact("REAL", ct);
            case DOUBLE -> MappedType.exact("DOUBLE", ct);
            case CHAR -> ct.origin() == DatabaseType.DB2 ? db2Char(n, ct) : charactersChar(n, ct);
            case VARCHAR -> ct.origin() == DatabaseType.DB2 ? db2Varchar(n, ct) : charactersVarchar(n, ct);
            case NCHAR ->
                n == null || n <= 127
                        ? MappedType.exact("GRAPHIC(" + orDefault(n, 1) + ")", ct)
                        : n <= 16336
                                ? MappedType.exact("VARGRAPHIC(" + n + ")", ct)
                                : MappedType.exact("DBCLOB(512M)", ct);
            case NVARCHAR ->
                n == null
                        ? MappedType.noted("DBCLOB(512M)", ct, "Unknown length, using DBCLOB")
                        : n <= 16336
                                ? MappedType.exact("VARGRAPHIC(" + n + ")", ct)
                                : MappedType.noted("DBCLOB(512M)", ct, "Text longer than 16336 becomes DBCLOB");
            case CLOB -> MappedType.exact("CLOB(1G)", ct);
            case NCLOB -> MappedType.exact("DBCLOB(512M)", ct);
            case BINARY ->
                n != null && n <= 255
                        ? MappedType.exact("BINARY(" + n + ")", ct)
                        : n != null && n <= 32672
                                ? MappedType.exact("VARBINARY(" + n + ")", ct)
                                : MappedType.exact("BLOB(1G)", ct);
            case VARBINARY ->
                n != null && n <= 32672
                        ? MappedType.exact("VARBINARY(" + n + ")", ct)
                        : MappedType.exact("BLOB(1G)", ct);
            case BLOB -> MappedType.exact("BLOB(1G)", ct);
            case DATE -> MappedType.exact("DATE", ct);
            case TIME ->
                ct.precision() != null && ct.precision() > 0
                        ? MappedType.lossy("TIME", ct, "Db2 TIME has no fractional seconds")
                        : MappedType.exact("TIME", ct);
            case TIMESTAMP -> MappedType.exact("TIMESTAMP(" + Math.min(orDefault(ct.precision(), 6), 12) + ")", ct);
            case TIMESTAMP_TZ ->
                MappedType.lossy(
                        "TIMESTAMP(" + Math.min(orDefault(ct.precision(), 6), 12) + ")",
                        ct,
                        "Db2 LUW has no time-zone type; values are stored in UTC");
            case UUID -> MappedType.noted("CHAR(36)", ct, "UUID stored as text");
            case JSON -> MappedType.noted("CLOB(1G)", ct, "JSON stored as CLOB");
            case XML -> MappedType.exact("XML", ct);
        };
    }

    // Db2 CHAR/VARCHAR lengths count bytes, while Oracle, SQL Server and PostgreSQL lengths count characters.
    // Text from those engines gets CODEUNITS32 (character) lengths, so multi-byte text such as "é" or "日本"
    // always fits. Db2 -> Db2 keeps the original byte lengths.

    private static MappedType db2Char(Integer n, CanonicalType ct) {
        if (n == null || n <= 255) return MappedType.exact("CHAR(" + orDefault(n, 1) + ")", ct);
        return db2Varchar(n, ct);
    }

    private static MappedType db2Varchar(Integer n, CanonicalType ct) {
        if (n == null) return MappedType.noted("CLOB(1G)", ct, "Unknown length, using CLOB");
        if (n <= 32672) return MappedType.exact("VARCHAR(" + n + ")", ct);
        return MappedType.noted("CLOB(1G)", ct, "Text longer than 32672 bytes becomes CLOB");
    }

    private static MappedType charactersChar(Integer n, CanonicalType ct) {
        int len = orDefault(n, 1);
        if (len <= 63) return MappedType.exact("CHAR(" + len + " CODEUNITS32)", ct);
        return charactersVarchar(len, ct);
    }

    private static MappedType charactersVarchar(Integer n, CanonicalType ct) {
        if (n == null) return MappedType.noted("CLOB(1G)", ct, "Unknown length, using CLOB");
        if (n <= 8168) return MappedType.exact("VARCHAR(" + n + " CODEUNITS32)", ct);
        return MappedType.noted("CLOB(1G)", ct, "Text longer than 8168 characters becomes CLOB");
    }

    @Override
    protected String textCast(String expression, ColumnMeta column) {
        if (column.baseTypeName().equals("XML")) return "XMLSERIALIZE(" + expression + " AS CLOB(1G))";
        return "CAST(NULL AS VARCHAR(1))";
    }

    @Override
    public List<SampleType> sampleTypes() {
        return List.of(
                SampleType.of("SMALLINT", Types.SMALLINT, "SMALLINT", 5, 0),
                SampleType.of("INTEGER", Types.INTEGER, "INTEGER", 10, 0),
                SampleType.of("BIGINT", Types.BIGINT, "BIGINT", 19, 0),
                SampleType.of("DECIMAL(15,2)", Types.DECIMAL, "DECIMAL", 15, 2),
                SampleType.of("DECFLOAT(34)", Types.OTHER, "DECFLOAT", 34, 0),
                SampleType.of("REAL", Types.REAL, "REAL", 24, null),
                SampleType.of("DOUBLE", Types.DOUBLE, "DOUBLE", 53, null),
                SampleType.of("CHAR(10)", Types.CHAR, "CHAR", 10, null),
                SampleType.of("VARCHAR(255)", Types.VARCHAR, "VARCHAR", 255, null),
                SampleType.of("LONG VARCHAR", Types.LONGVARCHAR, "LONG VARCHAR", 32700, null),
                SampleType.of("CLOB(1M)", Types.CLOB, "CLOB", 1048576, null),
                SampleType.of("GRAPHIC(10)", Types.NCHAR, "GRAPHIC", 10, null),
                SampleType.of("VARGRAPHIC(100)", Types.NVARCHAR, "VARGRAPHIC", 100, null),
                SampleType.of("DBCLOB(1M)", Types.NCLOB, "DBCLOB", 1048576, null),
                SampleType.of("CHAR(16) FOR BIT DATA", Types.BINARY, "CHAR () FOR BIT DATA", 16, null),
                SampleType.of("VARBINARY(255)", Types.VARBINARY, "VARBINARY", 255, null),
                SampleType.of("BLOB(1M)", Types.BLOB, "BLOB", 1048576, null),
                SampleType.of("DATE", Types.DATE, "DATE", 10, null),
                SampleType.of("TIME", Types.TIME, "TIME", 8, null),
                SampleType.of("TIMESTAMP(6)", Types.TIMESTAMP, "TIMESTAMP", 26, 6),
                SampleType.of("XML", Types.SQLXML, "XML", null, null),
                SampleType.of("BOOLEAN", Types.BOOLEAN, "BOOLEAN", 1, null));
    }

    // ------------------------------------------------------------------ DDL & SQL

    @Override
    public String columnDefinition(
            String quotedName, String type, String defaultExpression, boolean identity, boolean nullable) {
        StringBuilder sb = new StringBuilder(quotedName).append(' ').append(type);
        if (!nullable || identity) sb.append(" NOT NULL");
        if (identity) {
            sb.append(' ').append(identityClause());
        } else if (defaultExpression != null) {
            sb.append(" DEFAULT ").append(defaultExpression);
        }
        return sb.toString();
    }

    @Override
    public String truncate(String qualifiedTable) {
        return "TRUNCATE TABLE " + qualifiedTable + " IMMEDIATE";
    }

    @Override
    public List<String> resetIdentity(
            String qualifiedTable, String schema, String table, String column, long nextValue) {
        return List.of("ALTER TABLE " + qualifiedTable + " ALTER COLUMN " + quote(column) + " RESTART WITH "
                + Math.max(nextValue, 1));
    }

    @Override
    public String booleanLiteral(boolean value) {
        return value ? "TRUE" : "FALSE";
    }

    @Override
    public String currentTimestamp() {
        return "CURRENT TIMESTAMP";
    }

    @Override
    public String currentDate() {
        return "CURRENT DATE";
    }

    @Override
    public boolean supportsBoolean() {
        return true;
    }
}
