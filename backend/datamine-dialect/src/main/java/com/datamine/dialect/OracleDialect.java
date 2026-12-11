package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;

import java.sql.Types;
import java.util.List;
import java.util.Set;

/** Oracle Database 12.2+ (identity columns, 128-character names, FETCH FIRST). */
public class OracleDialect extends Dialect {

    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "SYS",
            "SYSTEM",
            "OUTLN",
            "DBSNMP",
            "APPQOSSYS",
            "AUDSYS",
            "CTXSYS",
            "DVSYS",
            "DVF",
            "GSMADMIN_INTERNAL",
            "LBACSYS",
            "MDSYS",
            "OJVMSYS",
            "OLAPSYS",
            "ORDDATA",
            "ORDPLUGINS",
            "ORDSYS",
            "SI_INFORMTN_SCHEMA",
            "WMSYS",
            "XDB",
            "XS$NULL",
            "ANONYMOUS",
            "GGSYS",
            "DIP",
            "REMOTE_SCHEDULER_AGENT",
            "SYSBACKUP",
            "SYSDG",
            "SYSKM",
            "SYSRAC",
            "SYS$UMF",
            "GSMCATUSER",
            "GSMUSER",
            "MDDATA",
            "ORACLE_OCM",
            "DGPDB_INT",
            "GSMROOTUSER",
            "VECSYS",
            "BAASSYS",
            "DBSFWUSER",
            "PUBLIC",
            "APEX_PUBLIC_USER",
            "FLOWS_FILES",
            "OPS$ORACLE");

    @Override
    public DatabaseType type() {
        return DatabaseType.ORACLE;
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
        return "SELECT 1 FROM DUAL";
    }

    @Override
    public boolean isSystemSchema(String schema) {
        String s = upper(schema);
        return s == null || SYSTEM_SCHEMAS.contains(s) || s.startsWith("APEX_") || s.startsWith("SYS$");
    }

    @Override
    public String defaultSchema(String username) {
        return upper(username);
    }

    // ------------------------------------------------------------------ types

    @Override
    public CanonicalType toCanonical(ColumnMeta c) {
        String t = c.baseTypeName();
        if (t.startsWith("SYS.")) t = t.substring(4);
        Integer size = c.size();
        Integer scale = c.scale();
        CanonicalType ct;
        if (t.equals("NUMBER")) {
            ct = number(size, scale);
        } else if (t.equals("FLOAT")) {
            ct = CanonicalType.of(CanonicalKind.DOUBLE).withNote("Oracle FLOAT (decimal) is stored as binary double");
        } else if (t.startsWith("TIMESTAMP")) {
            int digits = scale == null || scale < 0 ? 6 : Math.min(scale, 9);
            if (t.contains("LOCAL TIME ZONE")) {
                ct = CanonicalType.temporal(CanonicalKind.TIMESTAMP, digits)
                        .withNote("WITH LOCAL TIME ZONE semantics are not kept; values are copied in UTC");
            } else if (t.contains("TIME ZONE")) {
                ct = CanonicalType.temporal(CanonicalKind.TIMESTAMP_TZ, digits);
            } else {
                ct = CanonicalType.temporal(CanonicalKind.TIMESTAMP, digits);
            }
        } else if (t.startsWith("INTERVAL")) {
            ct = CanonicalType.sized(CanonicalKind.VARCHAR, 64).asText("INTERVAL is copied as text");
        } else {
            ct = switch (t) {
                case "BINARY_FLOAT" -> CanonicalType.of(CanonicalKind.REAL);
                case "BINARY_DOUBLE" -> CanonicalType.of(CanonicalKind.DOUBLE);
                case "VARCHAR2", "VARCHAR" -> CanonicalType.sized(CanonicalKind.VARCHAR, size);
                case "NVARCHAR2" -> CanonicalType.sized(CanonicalKind.NVARCHAR, size);
                case "CHAR" -> CanonicalType.sized(CanonicalKind.CHAR, size == null ? 1 : size);
                case "NCHAR" -> CanonicalType.sized(CanonicalKind.NCHAR, size == null ? 1 : size);
                case "CLOB" -> CanonicalType.of(CanonicalKind.CLOB);
                case "NCLOB" -> CanonicalType.of(CanonicalKind.NCLOB);
                case "LONG" -> CanonicalType.of(CanonicalKind.CLOB).withNote("Deprecated LONG is copied as CLOB");
                case "BLOB" -> CanonicalType.of(CanonicalKind.BLOB);
                case "RAW" -> CanonicalType.sized(CanonicalKind.VARBINARY, size);
                case "LONG RAW" -> CanonicalType.of(CanonicalKind.BLOB);
                case "DATE" ->
                    CanonicalType.temporal(CanonicalKind.TIMESTAMP, 0)
                            .withNote("Oracle DATE includes a time of day, so it maps to TIMESTAMP(0)");
                case "ROWID", "UROWID" ->
                    CanonicalType.sized(CanonicalKind.VARCHAR, 64).asText("ROWID is copied as text");
                case "XMLTYPE" -> CanonicalType.of(CanonicalKind.XML).asText(null);
                case "JSON" -> CanonicalType.of(CanonicalKind.JSON).asText(null);
                case "BOOLEAN" -> CanonicalType.of(CanonicalKind.BOOLEAN);
                case "VECTOR" -> CanonicalType.of(CanonicalKind.CLOB).asText("VECTOR is copied as text");
                case "BFILE" ->
                    CanonicalType.sized(CanonicalKind.VARCHAR, 1)
                            .asText("BFILE (external file) is not supported; values are copied as NULL");
                default -> null;
            };
            if (ct == null) {
                if (c.jdbcType() == Types.STRUCT
                        || c.jdbcType() == Types.ARRAY
                        || c.jdbcType() == Types.REF
                        || c.jdbcType() == Types.JAVA_OBJECT
                        || c.jdbcType() == Types.OTHER) {
                    ct = CanonicalType.of(CanonicalKind.CLOB)
                            .asText("Object type " + c.typeName() + " is not supported; values are copied as NULL");
                } else {
                    return byJdbcType(c);
                }
            }
        }
        return ct.from(type(), t);
    }

    private static CanonicalType number(Integer size, Integer scale) {
        if (size == null || size <= 0) {
            return CanonicalType.decimal(null, null);
        }
        int p = size;
        int s = scale == null || scale == -127 ? 0 : scale;
        if (s < 0) return CanonicalType.decimal(p - s, 0);
        if (s == 0) {
            // precision is kept so Oracle -> Oracle copies can restore NUMBER(p)
            if (p <= 4) return integral(CanonicalKind.SMALLINT, p);
            if (p <= 9) return integral(CanonicalKind.INTEGER, p);
            if (p <= 18) return integral(CanonicalKind.BIGINT, p);
        }
        return CanonicalType.decimal(p, s);
    }

    private static CanonicalType integral(CanonicalKind kind, int precision) {
        return new CanonicalType(kind, null, precision, null, false, null, null, null);
    }

    @Override
    public MappedType fromCanonical(CanonicalType ct) {
        Integer n = ct.length();
        if (ct.kind().isIntegral() && ct.origin() == DatabaseType.ORACLE && ct.precision() != null) {
            return MappedType.exact("NUMBER(" + ct.precision() + ")", ct);
        }
        return switch (ct.kind()) {
            case BOOLEAN -> MappedType.noted("NUMBER(1)", ct, "Stored as 1/0 (no BOOLEAN before Oracle 23ai)");
            case TINYINT -> MappedType.exact("NUMBER(3)", ct);
            case SMALLINT -> MappedType.exact("NUMBER(5)", ct);
            case INTEGER -> MappedType.exact("NUMBER(10)", ct);
            case BIGINT -> MappedType.exact("NUMBER(19)", ct);
            case DECIMAL -> {
                if (ct.precision() == null) yield MappedType.exact("NUMBER", ct);
                if (ct.precision() > 38)
                    yield MappedType.lossy("NUMBER", ct, "Precision above 38 digits is not supported");
                int s = ct.scale() == null ? 0 : ct.scale();
                yield MappedType.exact(
                        s == 0 ? "NUMBER(" + ct.precision() + ")" : "NUMBER(" + ct.precision() + "," + s + ")", ct);
            }
            case REAL -> MappedType.exact("BINARY_FLOAT", ct);
            case DOUBLE -> MappedType.exact("BINARY_DOUBLE", ct);
            case CHAR ->
                n == null || n <= 2000
                        ? MappedType.exact("CHAR(" + orDefault(n, 1) + " CHAR)", ct)
                        : n <= 4000
                                ? MappedType.noted(
                                        "VARCHAR2(" + n + " CHAR)", ct, "CHAR longer than 2000 becomes VARCHAR2")
                                : MappedType.noted("CLOB", ct, "CHAR longer than 4000 becomes CLOB");
            case VARCHAR ->
                n == null
                        ? MappedType.noted("VARCHAR2(4000 CHAR)", ct, "Unknown length, using 4000")
                        : n <= 4000
                                ? MappedType.exact("VARCHAR2(" + n + " CHAR)", ct)
                                : MappedType.noted("CLOB", ct, "Length " + n + " is above 4000, so CLOB is used");
            case NCHAR ->
                n == null || n <= 1000
                        ? MappedType.exact("NCHAR(" + orDefault(n, 1) + ")", ct)
                        : n <= 2000
                                ? MappedType.exact("NVARCHAR2(" + n + ")", ct)
                                : MappedType.noted("NCLOB", ct, "Length above 2000 becomes NCLOB");
            case NVARCHAR ->
                n == null
                        ? MappedType.noted("NVARCHAR2(2000)", ct, "Unknown length, using 2000")
                        : n <= 2000
                                ? MappedType.exact("NVARCHAR2(" + n + ")", ct)
                                : MappedType.noted("NCLOB", ct, "Length " + n + " is above 2000, so NCLOB is used");
            case CLOB -> MappedType.exact("CLOB", ct);
            case NCLOB -> MappedType.exact("NCLOB", ct);
            case BINARY, VARBINARY ->
                n != null && n <= 2000
                        ? MappedType.exact("RAW(" + n + ")", ct)
                        : MappedType.noted("BLOB", ct, "Binary longer than 2000 bytes becomes BLOB");
            case BLOB -> MappedType.exact("BLOB", ct);
            case DATE -> MappedType.exact("DATE", ct);
            case TIME ->
                MappedType.noted(
                        "TIMESTAMP(" + Math.min(orDefault(ct.precision(), 6), 9) + ")",
                        ct,
                        "Oracle has no TIME type; times are stored on 1970-01-01");
            case TIMESTAMP -> {
                if (ct.origin() == DatabaseType.ORACLE && "DATE".equals(ct.originType())) {
                    yield MappedType.exact("DATE", ct);
                }
                yield MappedType.exact("TIMESTAMP(" + Math.min(orDefault(ct.precision(), 6), 9) + ")", ct);
            }
            case TIMESTAMP_TZ ->
                MappedType.exact("TIMESTAMP(" + Math.min(orDefault(ct.precision(), 6), 9) + ") WITH TIME ZONE", ct);
            case UUID -> MappedType.noted("VARCHAR2(36 CHAR)", ct, "UUID stored as text");
            case JSON -> MappedType.noted("CLOB", ct, "JSON stored as CLOB");
            case XML -> MappedType.noted("CLOB", ct, "XML stored as CLOB");
        };
    }

    @Override
    protected String textCast(String expression, ColumnMeta column) {
        String t = column.baseTypeName();
        if (t.startsWith("SYS.")) t = t.substring(4);
        if (t.equals("XMLTYPE")) return "XMLSERIALIZE(CONTENT " + expression + " AS CLOB)";
        if (t.equals("JSON")) return "JSON_SERIALIZE(" + expression + " RETURNING CLOB)";
        if (t.equals("VECTOR")) return "FROM_VECTOR(" + expression + " RETURNING CLOB)";
        if (t.equals("ROWID") || t.equals("UROWID")) return "ROWIDTOCHAR(" + expression + ")";
        if (t.startsWith("INTERVAL")) return "TO_CHAR(" + expression + ")";
        return "CAST(NULL AS VARCHAR2(1))";
    }

    @Override
    public List<SampleType> sampleTypes() {
        return List.of(
                SampleType.of("NUMBER(1)", Types.NUMERIC, "NUMBER", 1, 0),
                SampleType.of("NUMBER(5)", Types.NUMERIC, "NUMBER", 5, 0),
                SampleType.of("NUMBER(10)", Types.NUMERIC, "NUMBER", 10, 0),
                SampleType.of("NUMBER(19)", Types.NUMERIC, "NUMBER", 19, 0),
                SampleType.of("NUMBER(38)", Types.NUMERIC, "NUMBER", 38, 0),
                SampleType.of("NUMBER(12,2)", Types.NUMERIC, "NUMBER", 12, 2),
                SampleType.of("NUMBER", Types.NUMERIC, "NUMBER", 0, -127),
                SampleType.of("FLOAT", Types.FLOAT, "FLOAT", 126, -127),
                SampleType.of("BINARY_FLOAT", 100, "BINARY_FLOAT", 4, null),
                SampleType.of("BINARY_DOUBLE", 101, "BINARY_DOUBLE", 8, null),
                SampleType.of("CHAR(10)", Types.CHAR, "CHAR", 10, null),
                SampleType.of("VARCHAR2(100)", Types.VARCHAR, "VARCHAR2", 100, null),
                SampleType.of("VARCHAR2(4000)", Types.VARCHAR, "VARCHAR2", 4000, null),
                SampleType.of("NCHAR(10)", Types.NCHAR, "NCHAR", 10, null),
                SampleType.of("NVARCHAR2(200)", Types.NVARCHAR, "NVARCHAR2", 200, null),
                SampleType.of("CLOB", Types.CLOB, "CLOB", null, null),
                SampleType.of("NCLOB", Types.NCLOB, "NCLOB", null, null),
                SampleType.of("LONG", Types.LONGVARCHAR, "LONG", null, null),
                SampleType.of("RAW(16)", Types.VARBINARY, "RAW", 16, null),
                SampleType.of("BLOB", Types.BLOB, "BLOB", null, null),
                SampleType.of("DATE", Types.TIMESTAMP, "DATE", 7, null),
                SampleType.of("TIMESTAMP(6)", Types.TIMESTAMP, "TIMESTAMP(6)", 11, 6),
                SampleType.of("TIMESTAMP(6) WITH TIME ZONE", -101, "TIMESTAMP(6) WITH TIME ZONE", 13, 6),
                SampleType.of("TIMESTAMP(6) WITH LOCAL TIME ZONE", -102, "TIMESTAMP(6) WITH LOCAL TIME ZONE", 11, 6),
                SampleType.of("INTERVAL DAY TO SECOND", -104, "INTERVAL DAY(2) TO SECOND(6)", null, null),
                SampleType.of("ROWID", Types.ROWID, "ROWID", null, null),
                SampleType.of("XMLTYPE", Types.SQLXML, "XMLTYPE", null, null),
                SampleType.of("JSON", 2016, "JSON", null, null),
                SampleType.of("BOOLEAN", Types.BOOLEAN, "BOOLEAN", null, null));
    }

    // ------------------------------------------------------------------ DDL & SQL

    @Override
    public String addColumn(String qualifiedTable, String columnDefinition) {
        return "ALTER TABLE " + qualifiedTable + " ADD (" + columnDefinition + ")";
    }

    @Override
    public String dropTable(String qualifiedTable) {
        return "DROP TABLE " + qualifiedTable + " CASCADE CONSTRAINTS";
    }

    @Override
    public List<String> resetIdentity(
            String qualifiedTable, String schema, String table, String column, long nextValue) {
        return List.of("ALTER TABLE " + qualifiedTable + " MODIFY (" + quote(column)
                + " GENERATED BY DEFAULT AS IDENTITY (START WITH LIMIT VALUE))");
    }

    @Override
    public String booleanLiteral(boolean value) {
        return value ? "1" : "0";
    }

    @Override
    public String currentTimestamp() {
        return "CURRENT_TIMESTAMP";
    }

    @Override
    public String currentDate() {
        return "TRUNC(SYSDATE)";
    }

    @Override
    public boolean supportsBoolean() {
        return false;
    }

    @Override
    public boolean emptyStringIsNull() {
        return true;
    }
}
