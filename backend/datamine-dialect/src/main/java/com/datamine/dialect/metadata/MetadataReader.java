package com.datamine.dialect.metadata;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.IndexMeta;
import com.datamine.dialect.model.PrimaryKeyMeta;
import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.model.TableRef;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Reads schemas, tables, columns, keys, indexes and foreign keys through {@link DatabaseMetaData}.
 * The caller owns the connection.
 */
public final class MetadataReader {

    private final Connection connection;
    private final Dialect dialect;
    private final DatabaseMetaData md;
    private final String catalog;

    public MetadataReader(Connection connection) throws SQLException {
        this.connection = connection;
        this.md = connection.getMetaData();
        this.dialect = Dialects.of(DatabaseType.fromProductName(md.getDatabaseProductName()));
        this.catalog = dialect.usesCatalog() ? connection.getCatalog() : null;
    }

    public Dialect dialect() {
        return dialect;
    }

    // ------------------------------------------------------------------ schemas & tables

    public List<String> schemas(boolean includeSystem) throws SQLException {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (dialect.type() == DatabaseType.ORACLE && !includeSystem) {
            // ORACLE_MAINTAINED is the reliable way to hide the dozens of built-in accounts (12c+).
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery("SELECT USERNAME FROM ALL_USERS WHERE ORACLE_MAINTAINED = 'N'")) {
                while (rs.next()) names.add(rs.getString(1));
                return new ArrayList<>(names);
            } catch (SQLException ignored) {
                names.clear(); // older versions: fall back to the static list below
            }
        }
        try (ResultSet rs = md.getSchemas()) {
            while (rs.next()) {
                String schema = trim(rs.getString("TABLE_SCHEM"));
                if (schema != null && (includeSystem || !dialect.isSystemSchema(schema))) names.add(schema);
            }
        }
        return new ArrayList<>(names);
    }

    public List<TableRef> tables(String schema) throws SQLException {
        List<TableRef> tables = new ArrayList<>();
        try (ResultSet rs = md.getTables(catalog, escape(schema), "%", dialect.tableTypes())) {
            while (rs.next()) {
                String tableSchema = trim(rs.getString("TABLE_SCHEM"));
                String name = trim(rs.getString("TABLE_NAME"));
                if (name == null || !sameName(schema, tableSchema) || name.startsWith("BIN$")) continue;
                String type = trim(rs.getString("TABLE_TYPE"));
                tables.add(new TableRef(
                        tableSchema,
                        name,
                        type != null && type.contains("VIEW") ? "VIEW" : "TABLE",
                        trim(rs.getString("REMARKS"))));
            }
        }
        tables.sort(Comparator.comparing(TableRef::name, String.CASE_INSENSITIVE_ORDER));
        return tables;
    }

    public Optional<TableMeta> table(String schema, String name) throws SQLException {
        Optional<TableRef> ref =
                tables(schema).stream().filter(t -> t.name().equals(name)).findFirst();
        if (ref.isEmpty()) {
            ref = tables(schema).stream()
                    .filter(t -> t.name().equalsIgnoreCase(name))
                    .findFirst();
        }
        if (ref.isEmpty()) return Optional.empty();
        return Optional.of(describe(ref.get(), columns(schema, ref.get().name())));
    }

    /**
     * Full metadata for several tables of one schema. Columns are read with one call for the whole schema;
     * keys, indexes and foreign keys need one call per table.
     *
     * @param names tables to describe; empty means every table (views excluded)
     */
    public List<TableMeta> tables(String schema, Collection<String> names) throws SQLException {
        Map<String, TableRef> refs = tables(schema).stream()
                .filter(t -> names == null || names.isEmpty()
                        ? "TABLE".equals(t.type())
                        : containsIgnoreCase(names, t.name()))
                .collect(Collectors.toMap(TableRef::name, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        Map<String, List<ColumnMeta>> columns = columns(schema);
        List<TableMeta> result = new ArrayList<>();
        for (TableRef ref : refs.values()) {
            result.add(describe(ref, columns.getOrDefault(ref.name(), List.of())));
        }
        return result;
    }

    // ------------------------------------------------------------------ columns

    /** All columns of a schema, grouped by table. */
    public Map<String, List<ColumnMeta>> columns(String schema) throws SQLException {
        return readColumns(schema, "%");
    }

    public List<ColumnMeta> columns(String schema, String table) throws SQLException {
        return readColumns(schema, escape(table)).getOrDefault(table, List.of());
    }

    private Map<String, List<ColumnMeta>> readColumns(String schema, String tablePattern) throws SQLException {
        Map<String, List<ColumnMeta>> byTable = new TreeMap<>();
        try (ResultSet rs = md.getColumns(catalog, escape(schema), tablePattern, "%")) {
            while (rs.next()) {
                // Read the row's columns in their order in the result set (2, 3, 4, 5, 6, 7, 9, 11, 12, 13, 17,
                // 23): Oracle returns COLUMN_DEF as a LONG stream, which closes once a later column is read
                // ("ORA-17027: Stream has already been closed").
                if (!sameName(schema, trim(rs.getString("TABLE_SCHEM")))) continue;
                String table = trim(rs.getString("TABLE_NAME"));
                String name = trim(rs.getString("COLUMN_NAME"));
                int dataType = rs.getInt("DATA_TYPE");
                String typeName = trim(rs.getString("TYPE_NAME"));
                int size = rs.getInt("COLUMN_SIZE");
                boolean sizeNull = rs.wasNull();
                int scale = rs.getInt("DECIMAL_DIGITS");
                boolean scaleNull = rs.wasNull();
                boolean nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                String remarks = trim(rs.getString("REMARKS"));
                String defaultValue = trim(rs.getString("COLUMN_DEF"));
                int position = rs.getInt("ORDINAL_POSITION");
                boolean autoIncrement = "YES".equalsIgnoreCase(optionalString(rs, "IS_AUTOINCREMENT"));
                ColumnMeta column = new ColumnMeta(
                        name,
                        position,
                        dataType,
                        typeName,
                        sizeNull ? null : size,
                        scaleNull ? null : scale,
                        nullable,
                        defaultValue,
                        autoIncrement,
                        remarks);
                byTable.computeIfAbsent(table, k -> new ArrayList<>()).add(column);
            }
        }
        byTable.values().forEach(list -> list.sort(Comparator.comparingInt(ColumnMeta::position)));
        return byTable;
    }

    // ------------------------------------------------------------------ keys, indexes, foreign keys

    private TableMeta describe(TableRef ref, List<ColumnMeta> columns) throws SQLException {
        boolean isTable = "TABLE".equals(ref.type());
        PrimaryKeyMeta pk = isTable ? primaryKey(ref.schema(), ref.name()) : null;
        List<IndexMeta> indexes = isTable ? indexes(ref.schema(), ref.name()) : List.of();
        List<ForeignKeyMeta> fks = isTable ? foreignKeys(ref.schema(), ref.name()) : List.of();
        return new TableMeta(
                ref.schema(), ref.name(), ref.type(), ref.remarks(), List.copyOf(columns), pk, indexes, fks);
    }

    public PrimaryKeyMeta primaryKey(String schema, String table) throws SQLException {
        Map<Integer, String> cols = new TreeMap<>();
        String name = null;
        try (ResultSet rs = md.getPrimaryKeys(catalog, schema, table)) {
            while (rs.next()) {
                cols.put(rs.getInt("KEY_SEQ"), trim(rs.getString("COLUMN_NAME")));
                name = trim(rs.getString("PK_NAME"));
            }
        }
        return cols.isEmpty() ? null : new PrimaryKeyMeta(name, List.copyOf(cols.values()));
    }

    public List<IndexMeta> indexes(String schema, String table) throws SQLException {
        record Part(int position, String column, boolean desc) {}
        Map<String, List<Part>> parts = new LinkedHashMap<>();
        Map<String, Boolean> unique = new LinkedHashMap<>();
        // approximate=true: Oracle would otherwise run ANALYZE TABLE on the source
        try (ResultSet rs = md.getIndexInfo(catalog, schema, table, false, true)) {
            while (rs.next()) {
                if (rs.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) continue;
                String name = trim(rs.getString("INDEX_NAME"));
                if (name == null) continue;
                parts.computeIfAbsent(name, k -> new ArrayList<>())
                        .add(new Part(
                                rs.getInt("ORDINAL_POSITION"),
                                trim(rs.getString("COLUMN_NAME")),
                                "D".equalsIgnoreCase(rs.getString("ASC_OR_DESC"))));
                unique.put(name, !rs.getBoolean("NON_UNIQUE"));
            }
        }
        List<IndexMeta> indexes = new ArrayList<>();
        parts.forEach((name, list) -> {
            list.sort(Comparator.comparingInt(Part::position));
            indexes.add(new IndexMeta(
                    name,
                    unique.get(name),
                    list.stream().map(Part::column).toList(),
                    list.stream().map(Part::desc).toList()));
        });
        return indexes;
    }

    public List<ForeignKeyMeta> foreignKeys(String schema, String table) throws SQLException {
        record Part(int seq, String column, String refSchema, String refTable, String refColumn, int deleteRule) {}
        Map<String, List<Part>> parts = new LinkedHashMap<>();
        try (ResultSet rs = md.getImportedKeys(catalog, schema, table)) {
            while (rs.next()) {
                String name = trim(rs.getString("FK_NAME"));
                if (name == null) name = "FK_" + table + "_" + trim(rs.getString("PKTABLE_NAME"));
                parts.computeIfAbsent(name, k -> new ArrayList<>())
                        .add(new Part(
                                rs.getInt("KEY_SEQ"),
                                trim(rs.getString("FKCOLUMN_NAME")),
                                trim(rs.getString("PKTABLE_SCHEM")),
                                trim(rs.getString("PKTABLE_NAME")),
                                trim(rs.getString("PKCOLUMN_NAME")),
                                rs.getInt("DELETE_RULE")));
            }
        }
        List<ForeignKeyMeta> fks = new ArrayList<>();
        parts.forEach((name, list) -> {
            list.sort(Comparator.comparingInt(Part::seq));
            Part first = list.getFirst();
            fks.add(new ForeignKeyMeta(
                    name,
                    list.stream().map(Part::column).toList(),
                    first.refSchema(),
                    first.refTable(),
                    list.stream().map(Part::refColumn).toList(),
                    deleteRule(first.deleteRule())));
        });
        return fks;
    }

    /** Foreign keys of other tables that point to {@code schema.table} (needed before dropping it). */
    public List<ReferencingKey> referencingKeys(String schema, String table) throws SQLException {
        record Part(
                int seq,
                String fkSchema,
                String fkTable,
                String name,
                String fkColumn,
                String pkColumn,
                int deleteRule) {}
        Map<String, List<Part>> parts = new LinkedHashMap<>();
        try (ResultSet rs = md.getExportedKeys(catalog, schema, table)) {
            while (rs.next()) {
                String fkSchema = trim(rs.getString("FKTABLE_SCHEM"));
                String fkTable = trim(rs.getString("FKTABLE_NAME"));
                String name = trim(rs.getString("FK_NAME"));
                if (name == null) name = "FK_" + fkTable + "_" + table;
                parts.computeIfAbsent(fkSchema + "." + fkTable + "." + name, k -> new ArrayList<>())
                        .add(new Part(
                                rs.getInt("KEY_SEQ"),
                                fkSchema,
                                fkTable,
                                name,
                                trim(rs.getString("FKCOLUMN_NAME")),
                                trim(rs.getString("PKCOLUMN_NAME")),
                                rs.getInt("DELETE_RULE")));
            }
        }
        List<ReferencingKey> keys = new ArrayList<>();
        parts.values().forEach(list -> {
            list.sort(Comparator.comparingInt(Part::seq));
            Part first = list.getFirst();
            keys.add(new ReferencingKey(
                    first.fkSchema(),
                    first.fkTable(),
                    new ForeignKeyMeta(
                            first.name(),
                            list.stream().map(Part::fkColumn).toList(),
                            schema,
                            table,
                            list.stream().map(Part::pkColumn).toList(),
                            deleteRule(first.deleteRule()))));
        });
        return keys;
    }

    private static String deleteRule(int rule) {
        return switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeySetNull -> "SET_NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET_DEFAULT";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            default -> "NO_ACTION";
        };
    }

    // ------------------------------------------------------------------ helpers

    /** Escapes LIKE wildcards so names such as HR_APP match exactly. */
    private String escape(String name) throws SQLException {
        if (name == null) return null;
        String esc = md.getSearchStringEscape();
        if (esc == null || esc.isEmpty()) return name;
        return name.replace(esc, esc + esc).replace("_", esc + "_").replace("%", esc + "%");
    }

    private static boolean sameName(String expected, String actual) {
        return expected == null || (actual != null && actual.equalsIgnoreCase(expected));
    }

    private static boolean containsIgnoreCase(Collection<String> names, String name) {
        return names.stream().anyMatch(n -> n.equalsIgnoreCase(name));
    }

    private static String optionalString(ResultSet rs, String column) {
        try {
            return rs.getString(column);
        } catch (SQLException e) {
            return null;
        }
    }

    private static String trim(String s) {
        return s == null ? null : s.strip().isEmpty() ? null : s.strip();
    }

    @Override
    public String toString() {
        return "MetadataReader[" + dialect.type().name().toLowerCase(Locale.ROOT) + "]";
    }
}
