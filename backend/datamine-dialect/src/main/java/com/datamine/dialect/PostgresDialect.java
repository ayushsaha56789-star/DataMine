package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;

import java.sql.Types;
import java.util.List;
import java.util.Locale;

/** PostgreSQL 12+. */
public class PostgresDialect extends Dialect {

    @Override
    public DatabaseType type() {
        return DatabaseType.POSTGRESQL;
    }

    @Override
    public IdentifierCase identifierCase() {
        return IdentifierCase.LOWER;
    }

    @Override
    public int maxIdentifierLength() {
        return 63;
    }

    @Override
    public String testQuery() {
        return "SELECT 1";
    }

    @Override
    public String[] tableTypes() {
        return new String[] {"TABLE", "VIEW", "PARTITIONED TABLE"};
    }

    @Override
    public boolean isSystemSchema(String schema) {
        if (schema == null) return true;
        String s = schema.toLowerCase(Locale.ROOT);
        return s.equals("information_schema")
                || s.equals("pg_catalog")
                || s.startsWith("pg_toast")
                || s.startsWith("pg_temp");
    }

    @Override
    public String defaultSchema(String username) {
        return "public";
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
        if (t.startsWith("_")) {
            return CanonicalType.of(CanonicalKind.CLOB)
                    .asText("Array is copied as text")
                    .from(type(), t);
        }
        CanonicalType ct = switch (t) {
            case "BOOL", "BOOLEAN" -> CanonicalType.of(CanonicalKind.BOOLEAN);
            case "INT2", "SMALLSERIAL", "SMALLINT" -> CanonicalType.of(CanonicalKind.SMALLINT);
            case "INT4", "SERIAL", "INTEGER", "INT" -> CanonicalType.of(CanonicalKind.INTEGER);
            case "INT8", "BIGSERIAL", "BIGINT", "OID" -> CanonicalType.of(CanonicalKind.BIGINT);
            case "NUMERIC", "DECIMAL" ->
                size == null || size <= 0 || size > 1000
                        ? CanonicalType.decimal(null, null)
                        : CanonicalType.decimal(size, scale);
            case "MONEY" -> CanonicalType.decimal(19, 2);
            case "FLOAT4", "REAL" -> CanonicalType.of(CanonicalKind.REAL);
            case "FLOAT8", "DOUBLE PRECISION" -> CanonicalType.of(CanonicalKind.DOUBLE);
            case "BPCHAR", "CHAR", "CHARACTER" ->
                CanonicalType.sized(CanonicalKind.CHAR, size == null || size <= 0 ? 1 : size);
            case "VARCHAR", "CHARACTER VARYING" ->
                validLength(size) && size < 10_485_760
                        ? CanonicalType.sized(CanonicalKind.VARCHAR, size)
                        : CanonicalType.of(CanonicalKind.CLOB);
            case "TEXT", "CITEXT" -> CanonicalType.of(CanonicalKind.CLOB);
            case "NAME" -> CanonicalType.sized(CanonicalKind.VARCHAR, 63);
            case "BYTEA" -> CanonicalType.of(CanonicalKind.BLOB);
            case "DATE" -> CanonicalType.of(CanonicalKind.DATE);
            case "TIME" -> CanonicalType.temporal(CanonicalKind.TIME, scale == null ? 6 : scale);
            case "TIMETZ" ->
                CanonicalType.temporal(CanonicalKind.TIME, scale == null ? 6 : scale)
                        .withNote("time zone offset of TIME WITH TIME ZONE is dropped");
            case "TIMESTAMP" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, scale == null ? 6 : scale);
            case "TIMESTAMPTZ" -> CanonicalType.temporal(CanonicalKind.TIMESTAMP_TZ, scale == null ? 6 : scale);
            case "INTERVAL" -> CanonicalType.sized(CanonicalKind.VARCHAR, 64).asText("INTERVAL is copied as text");
            case "UUID" -> CanonicalType.of(CanonicalKind.UUID);
            case "JSON", "JSONB" -> CanonicalType.of(CanonicalKind.JSON).asText(null);
            case "XML" -> CanonicalType.of(CanonicalKind.XML).asText(null);
            case "INET", "CIDR", "MACADDR", "MACADDR8" ->
                CanonicalType.sized(CanonicalKind.VARCHAR, 64)
                        .asText(t.toLowerCase(Locale.ROOT) + " is copied as text");
            case "BIT" ->
                size == null || size <= 1
                        ? CanonicalType.of(CanonicalKind.BOOLEAN)
                        : CanonicalType.sized(CanonicalKind.VARCHAR, size).asText("bit string is copied as text");
            case "VARBIT" ->
                CanonicalType.sized(CanonicalKind.VARCHAR, validLength(size) ? size : 4000)
                        .asText("bit string is copied as text");
            default -> null;
        };
        if (ct != null) return ct.from(type(), t);
        if (c.jdbcType() == Types.VARCHAR || c.jdbcType() == Types.CHAR) {
            // enums and other user-defined text-like types
            return CanonicalType.sized(CanonicalKind.VARCHAR, validLength(size) && size < 10_485_760 ? size : 255)
                    .asText(c.typeName() + " is copied as text")
                    .from(type(), t);
        }
        if (c.jdbcType() == Types.OTHER
                || c.jdbcType() == Types.STRUCT
                || c.jdbcType() == Types.ARRAY
                || c.jdbcType() == Types.DISTINCT
                || c.jdbcType() == Types.JAVA_OBJECT) {
            return CanonicalType.of(CanonicalKind.CLOB)
                    .asText(c.typeName() + " is copied as text")
                    .from(type(), t);
        }
        return byJdbcType(c);
    }

    @Override
    public MappedType fromCanonical(CanonicalType ct) {
        Integer n = ct.length();
        return switch (ct.kind()) {
            case BOOLEAN -> MappedType.exact("BOOLEAN", ct);
            case TINYINT, SMALLINT -> MappedType.exact("SMALLINT", ct);
            case INTEGER -> MappedType.exact("INTEGER", ct);
            case BIGINT -> MappedType.exact("BIGINT", ct);
            case DECIMAL -> {
                if (ct.precision() == null || ct.precision() > 1000) yield MappedType.exact("NUMERIC", ct);
                int s = ct.scale() == null ? 0 : ct.scale();
                if (s < 0) yield MappedType.exact("NUMERIC(" + (ct.precision() - s) + ")", ct);
                yield MappedType.exact(
                        s == 0 ? "NUMERIC(" + ct.precision() + ")" : "NUMERIC(" + ct.precision() + "," + s + ")", ct);
            }
            case REAL -> MappedType.exact("REAL", ct);
            case DOUBLE -> MappedType.exact("DOUBLE PRECISION", ct);
            case CHAR, NCHAR -> MappedType.exact("CHAR(" + orDefault(n, 1) + ")", ct);
            case VARCHAR, NVARCHAR ->
                n == null ? MappedType.exact("TEXT", ct) : MappedType.exact("VARCHAR(" + n + ")", ct);
            case CLOB, NCLOB -> MappedType.exact("TEXT", ct);
            case BINARY, VARBINARY, BLOB -> MappedType.exact("BYTEA", ct);
            case DATE -> MappedType.exact("DATE", ct);
            case TIME -> {
                int p = orDefault(ct.precision(), 6);
                yield p > 6
                        ? MappedType.lossy("TIME(6)", ct, "Fractional seconds beyond 6 digits are rounded")
                        : MappedType.exact("TIME(" + p + ")", ct);
            }
            case TIMESTAMP -> {
                int p = orDefault(ct.precision(), 6);
                yield p > 6
                        ? MappedType.lossy("TIMESTAMP(6)", ct, "Fractional seconds beyond 6 digits are rounded")
                        : MappedType.exact("TIMESTAMP(" + p + ")", ct);
            }
            case TIMESTAMP_TZ -> {
                int p = orDefault(ct.precision(), 6);
                yield p > 6
                        ? MappedType.lossy(
                                "TIMESTAMP(6) WITH TIME ZONE", ct, "Fractional seconds beyond 6 digits are rounded")
                        : MappedType.exact("TIMESTAMP(" + p + ") WITH TIME ZONE", ct);
            }
            case UUID -> MappedType.exact("UUID", ct);
            case JSON -> MappedType.exact("JSONB", ct);
            case XML -> MappedType.exact("XML", ct);
        };
    }

    @Override
    public String readExpression(String alias, ColumnMeta column, CanonicalType canonical) {
        if ("MONEY".equals(column.baseTypeName())) {
            return alias + "." + quote(column.name()) + "::numeric";
        }
        return super.readExpression(alias, column, canonical);
    }

    @Override
    protected String textCast(String expression, ColumnMeta column) {
        return expression + "::text";
    }

    @Override
    public List<SampleType> sampleTypes() {
        return List.of(
                SampleType.of("boolean", Types.BIT, "bool", 1, null),
                SampleType.of("smallint", Types.SMALLINT, "int2", 5, 0),
                SampleType.of("integer", Types.INTEGER, "int4", 10, 0),
                SampleType.of("serial", Types.INTEGER, "serial", 10, 0),
                SampleType.of("bigint", Types.BIGINT, "int8", 19, 0),
                SampleType.of("numeric(12,2)", Types.NUMERIC, "numeric", 12, 2),
                SampleType.of("numeric", Types.NUMERIC, "numeric", 0, 0),
                SampleType.of("real", Types.REAL, "float4", 8, null),
                SampleType.of("double precision", Types.DOUBLE, "float8", 17, null),
                SampleType.of("money", Types.DOUBLE, "money", 0, null),
                SampleType.of("char(10)", Types.CHAR, "bpchar", 10, null),
                SampleType.of("varchar(255)", Types.VARCHAR, "varchar", 255, null),
                SampleType.of("varchar", Types.VARCHAR, "varchar", 2147483647, null),
                SampleType.of("text", Types.VARCHAR, "text", 2147483647, null),
                SampleType.of("bytea", Types.BINARY, "bytea", 2147483647, null),
                SampleType.of("date", Types.DATE, "date", 13, null),
                SampleType.of("time", Types.TIME, "time", 15, 6),
                SampleType.of("timetz", Types.TIME, "timetz", 21, 6),
                SampleType.of("timestamp", Types.TIMESTAMP, "timestamp", 29, 6),
                SampleType.of("timestamptz", Types.TIMESTAMP, "timestamptz", 35, 6),
                SampleType.of("interval", Types.OTHER, "interval", 49, 6),
                SampleType.of("uuid", Types.OTHER, "uuid", 2147483647, null),
                SampleType.of("json", Types.OTHER, "json", 2147483647, null),
                SampleType.of("jsonb", Types.OTHER, "jsonb", 2147483647, null),
                SampleType.of("xml", Types.SQLXML, "xml", 2147483647, null),
                SampleType.of("inet", Types.OTHER, "inet", 2147483647, null),
                SampleType.of("integer[]", Types.ARRAY, "_int4", 10, null),
                SampleType.of("enum (user type)", Types.VARCHAR, "mood", 2147483647, null));
    }

    // ------------------------------------------------------------------ DDL & SQL

    @Override
    public String dropTable(String qualifiedTable) {
        return "DROP TABLE " + qualifiedTable + " CASCADE";
    }

    @Override
    public String limitSuffix(Integer limit) {
        return limit == null ? "" : " LIMIT " + limit;
    }

    @Override
    public List<String> resetIdentity(
            String qualifiedTable, String schema, String table, String column, long nextValue) {
        String tableLiteral = qualifiedTable.replace("'", "''");
        String columnLiteral = column.replace("'", "''");
        return List.of("SELECT setval(pg_get_serial_sequence('" + tableLiteral + "', '" + columnLiteral + "'), "
                + Math.max(nextValue, 1) + ", false)");
    }

    @Override
    public String booleanLiteral(boolean value) {
        return value ? "TRUE" : "FALSE";
    }

    @Override
    public String currentTimestamp() {
        return "CURRENT_TIMESTAMP";
    }

    @Override
    public String currentDate() {
        return "CURRENT_DATE";
    }

    @Override
    public boolean supportsBoolean() {
        return true;
    }

    @Override
    public boolean rejectsNulCharacters() {
        return true;
    }
}
