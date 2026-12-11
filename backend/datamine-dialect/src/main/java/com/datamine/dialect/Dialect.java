package com.datamine.dialect;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;

import java.sql.Types;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Everything that differs between engines: identifier rules, type mapping in both directions, DDL and SQL spelling.
 * Implementations are stateless and thread-safe.
 */
public abstract class Dialect {

    /** A representative native type, used to show the type-mapping matrix. */
    public record SampleType(String label, ColumnMeta column) {
        public static SampleType of(String label, int jdbcType, String typeName, Integer size, Integer scale) {
            return new SampleType(
                    label, new ColumnMeta("C", 1, jdbcType, typeName, size, scale, true, null, false, null));
        }
    }

    public abstract DatabaseType type();

    public abstract IdentifierCase identifierCase();

    public abstract int maxIdentifierLength();

    public abstract String testQuery();

    public abstract boolean isSystemSchema(String schema);

    /** The schema a new connection works in by default. */
    public abstract String defaultSchema(String username);

    public String[] tableTypes() {
        return new String[] {"TABLE", "VIEW"};
    }

    /** SQL Server scopes metadata by catalog (database); the others by schema only. */
    public boolean usesCatalog() {
        return false;
    }

    // ------------------------------------------------------------------ identifiers

    public String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    public String qualify(String schema, String name) {
        return schema == null || schema.isBlank() ? quote(name) : quote(schema) + "." + quote(name);
    }

    /** Index names: Oracle and Db2 put indexes in a schema; PostgreSQL and SQL Server take the table's. */
    public String indexName(String schema, String index) {
        return qualify(schema, index);
    }

    // ------------------------------------------------------------------ types

    /** Native column type to canonical type (source side). */
    public abstract CanonicalType toCanonical(ColumnMeta column);

    /** Canonical type to DDL type (target side). */
    public abstract MappedType fromCanonical(CanonicalType type);

    /** Representative native types for the mapping matrix. */
    public abstract List<SampleType> sampleTypes();

    /** Expression used in SELECT lists. Exotic types are converted to text on the server. */
    public String readExpression(String alias, ColumnMeta column, CanonicalType canonical) {
        String ref = alias + "." + quote(column.name());
        return canonical.readAsText() ? textCast(ref, column) : ref;
    }

    protected abstract String textCast(String expression, ColumnMeta column);

    /** Shared fallback when a native type name is not recognised: decide by the JDBC type code. */
    protected CanonicalType byJdbcType(ColumnMeta c) {
        Integer size = c.size();
        CanonicalType t = switch (c.jdbcType()) {
            case Types.BIT, Types.BOOLEAN -> CanonicalType.of(CanonicalKind.BOOLEAN);
            case Types.TINYINT -> CanonicalType.of(CanonicalKind.TINYINT);
            case Types.SMALLINT -> CanonicalType.of(CanonicalKind.SMALLINT);
            case Types.INTEGER -> CanonicalType.of(CanonicalKind.INTEGER);
            case Types.BIGINT -> CanonicalType.of(CanonicalKind.BIGINT);
            case Types.NUMERIC, Types.DECIMAL ->
                size != null && size > 0 && size <= 1000
                        ? CanonicalType.decimal(size, c.scale() == null || c.scale() < 0 ? 0 : c.scale())
                        : CanonicalType.decimal(null, null);
            case Types.REAL -> CanonicalType.of(CanonicalKind.REAL);
            case Types.FLOAT, Types.DOUBLE -> CanonicalType.of(CanonicalKind.DOUBLE);
            case Types.CHAR -> CanonicalType.sized(CanonicalKind.CHAR, size);
            case Types.NCHAR -> CanonicalType.sized(CanonicalKind.NCHAR, size);
            case Types.VARCHAR ->
                validLength(size)
                        ? CanonicalType.sized(CanonicalKind.VARCHAR, size)
                        : CanonicalType.of(CanonicalKind.CLOB);
            case Types.NVARCHAR ->
                validLength(size)
                        ? CanonicalType.sized(CanonicalKind.NVARCHAR, size)
                        : CanonicalType.of(CanonicalKind.NCLOB);
            case Types.LONGVARCHAR, Types.CLOB -> CanonicalType.of(CanonicalKind.CLOB);
            case Types.LONGNVARCHAR, Types.NCLOB -> CanonicalType.of(CanonicalKind.NCLOB);
            case Types.BINARY -> CanonicalType.sized(CanonicalKind.BINARY, size);
            case Types.VARBINARY ->
                validLength(size)
                        ? CanonicalType.sized(CanonicalKind.VARBINARY, size)
                        : CanonicalType.of(CanonicalKind.BLOB);
            case Types.LONGVARBINARY, Types.BLOB -> CanonicalType.of(CanonicalKind.BLOB);
            case Types.DATE -> CanonicalType.of(CanonicalKind.DATE);
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> CanonicalType.temporal(CanonicalKind.TIME, c.scale());
            case Types.TIMESTAMP -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, c.scale());
            case Types.TIMESTAMP_WITH_TIMEZONE -> CanonicalType.temporal(CanonicalKind.TIMESTAMP_TZ, c.scale());
            case Types.SQLXML -> CanonicalType.of(CanonicalKind.XML).asText(null);
            default ->
                CanonicalType.of(CanonicalKind.CLOB)
                        .asText("Unsupported type " + c.typeName() + ": values are copied as text");
        };
        return t.from(type(), c.baseTypeName());
    }

    protected static boolean validLength(Integer size) {
        return size != null && size > 0 && size < 1_000_000;
    }

    protected static int orDefault(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    // ------------------------------------------------------------------ DDL

    public String identityClause() {
        return "GENERATED BY DEFAULT AS IDENTITY";
    }

    public String columnDefinition(
            String quotedName, String type, String defaultExpression, boolean identity, boolean nullable) {
        StringBuilder sb = new StringBuilder(quotedName).append(' ').append(type);
        if (identity) {
            sb.append(' ').append(identityClause());
        } else if (defaultExpression != null) {
            sb.append(" DEFAULT ").append(defaultExpression);
        }
        if (!nullable) sb.append(" NOT NULL");
        return sb.toString();
    }

    public String createTable(
            String qualifiedTable,
            List<String> columnDefinitions,
            String primaryKeyName,
            List<String> primaryKeyColumns) {
        StringBuilder sb =
                new StringBuilder("CREATE TABLE ").append(qualifiedTable).append(" (\n");
        for (int i = 0; i < columnDefinitions.size(); i++) {
            sb.append("    ").append(columnDefinitions.get(i));
            if (i < columnDefinitions.size() - 1 || (primaryKeyColumns != null && !primaryKeyColumns.isEmpty()))
                sb.append(',');
            sb.append('\n');
        }
        if (primaryKeyColumns != null && !primaryKeyColumns.isEmpty()) {
            sb.append("    CONSTRAINT ")
                    .append(quote(primaryKeyName))
                    .append(" PRIMARY KEY (")
                    .append(primaryKeyColumns.stream().map(this::quote).collect(Collectors.joining(", ")))
                    .append(")\n");
        }
        return sb.append(')').toString();
    }

    public String createIndex(
            String schema,
            String indexName,
            String qualifiedTable,
            boolean unique,
            List<String> columns,
            List<Boolean> descending) {
        StringBuilder cols = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) cols.append(", ");
            cols.append(quote(columns.get(i)));
            if (descending != null && i < descending.size() && Boolean.TRUE.equals(descending.get(i)))
                cols.append(" DESC");
        }
        return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + indexName(schema, indexName) + " ON " + qualifiedTable
                + " (" + cols + ")";
    }

    public String addForeignKey(
            String qualifiedTable,
            String name,
            List<String> columns,
            String qualifiedRefTable,
            List<String> refColumns,
            String onDelete) {
        String rule = switch (onDelete == null ? "" : onDelete) {
            case "CASCADE" -> " ON DELETE CASCADE";
            case "SET_NULL" -> " ON DELETE SET NULL";
            default -> "";
        };
        return "ALTER TABLE " + qualifiedTable + " ADD CONSTRAINT " + quote(name) + " FOREIGN KEY ("
                + columns.stream().map(this::quote).collect(Collectors.joining(", ")) + ") REFERENCES "
                + qualifiedRefTable
                + " (" + refColumns.stream().map(this::quote).collect(Collectors.joining(", ")) + ")" + rule;
    }

    public String addColumn(String qualifiedTable, String columnDefinition) {
        return "ALTER TABLE " + qualifiedTable + " ADD COLUMN " + columnDefinition;
    }

    public String dropTable(String qualifiedTable) {
        return "DROP TABLE " + qualifiedTable;
    }

    /** Same spelling on all four engines. */
    public String dropForeignKey(String qualifiedTable, String constraintName) {
        return "ALTER TABLE " + qualifiedTable + " DROP CONSTRAINT " + quote(constraintName);
    }

    public String truncate(String qualifiedTable) {
        return "TRUNCATE TABLE " + qualifiedTable;
    }

    public String deleteAll(String qualifiedTable) {
        return "DELETE FROM " + qualifiedTable;
    }

    // ------------------------------------------------------------------ queries

    public String countExpression() {
        return "COUNT(*)";
    }

    /** Text placed right after SELECT to limit rows (SQL Server TOP). */
    public String limitPrefix(Integer limit) {
        return "";
    }

    /** Text appended to a query to limit rows. */
    public String limitSuffix(Integer limit) {
        return limit == null ? "" : " FETCH FIRST " + limit + " ROWS ONLY";
    }

    /** Statements that move an identity column's next value past {@code nextValue - 1}. */
    public abstract List<String> resetIdentity(
            String qualifiedTable, String schema, String table, String column, long nextValue);

    public abstract String booleanLiteral(boolean value);

    public abstract String currentTimestamp();

    public abstract String currentDate();

    /** Whether a BOOLEAN column type exists (otherwise booleans are written as 1/0). */
    public abstract boolean supportsBoolean();

    // ------------------------------------------------------------------ writing

    /** SQL Server needs IDENTITY_INSERT switched on to write explicit identity values. */
    public String identityInsert(String qualifiedTable, boolean on) {
        return null;
    }

    /** Strings may not contain NUL characters (PostgreSQL). */
    public boolean rejectsNulCharacters() {
        return false;
    }

    /** Oracle stores '' as NULL, which breaks NOT NULL columns. */
    public boolean emptyStringIsNull() {
        return false;
    }

    protected static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return type().label();
    }
}
