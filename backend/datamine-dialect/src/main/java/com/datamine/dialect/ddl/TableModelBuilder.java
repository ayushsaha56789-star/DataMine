package com.datamine.dialect.ddl;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.IndexMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;
import com.datamine.dialect.types.TypeMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Builds the target model of a source table: names, mapped types, identity, defaults, primary key, indexes and foreign
 * keys, honouring the column settings of a {@link RowTransformer} (dropped, renamed, retyped and computed columns).
 */
public final class TableModelBuilder {

    private final TypeMapper types;
    private final NameMapper names;
    private final DdlOptions options;
    /** Foreign-key columns (upper "TABLE.COLUMN") that reference an identity stored as BIGINT: see linkKeys. */
    private Set<String> bigintKeys = Set.of();

    public TableModelBuilder(TypeMapper types, NameMapper names, DdlOptions options) {
        this.types = types;
        this.names = names;
        this.options = options;
    }

    public NameMapper names() {
        return names;
    }

    /**
     * Tells the builder which tables are created together. An identity column with a whole-number decimal type (such
     * as Oracle's NUMBER or NUMBER(19)) is stored as BIGINT, because some engines only allow integer identities. A
     * foreign-key column that references it gets BIGINT too, so that the key can be created on engines that need
     * both sides to have the same type (PostgreSQL, SQL Server).
     */
    public TableModelBuilder linkKeys(Collection<TableMeta> tables) {
        Map<String, TableMeta> byName = new HashMap<>();
        tables.forEach(t -> byName.put(key(t.name()), t));
        Set<String> keys = new HashSet<>();
        for (TableMeta child : tables) {
            for (ForeignKeyMeta fk : child.foreignKeys()) {
                TableMeta parent = byName.get(key(fk.refTable()));
                if (parent == null) continue;
                for (int i = 0;
                        i < Math.min(fk.columns().size(), fk.refColumns().size());
                        i++) {
                    boolean bigintIdentity = parent.column(fk.refColumns().get(i))
                            .map(c -> options.identity()
                                    && c.autoIncrement()
                                    && wholeDecimal(types.map(c).canonical()))
                            .orElse(false);
                    if (bigintIdentity)
                        keys.add(key(child.name()) + "." + key(fk.columns().get(i)));
                }
            }
        }
        this.bigintKeys = Set.copyOf(keys);
        return this;
    }

    private static boolean wholeDecimal(CanonicalType ct) {
        return ct.kind() == CanonicalKind.DECIMAL && (ct.scale() == null || ct.scale() == 0);
    }

    /** A transformer that copies every column with the configured naming rule. */
    public RowTransformer identityTransformer(TableMeta source) {
        return RowTransformer.identity(source.columns(), types::canonical, names::column);
    }

    /**
     * @param targetTable      explicit target table name, or null to derive it
     * @param transformer      column settings, or null to copy every column
     * @param refTableResolver maps a referenced source table name to its target name
     */
    public TargetTable build(
            TableMeta source,
            String targetSchema,
            String targetTable,
            RowTransformer transformer,
            UnaryOperator<String> refTableResolver) {
        Dialect target = types.target();
        RowTransformer rows = transformer == null ? identityTransformer(source) : transformer;
        String tableName =
                targetTable == null || targetTable.isBlank() ? names.table(source.name()) : targetTable.trim();
        List<String> warnings = new ArrayList<>();
        Map<String, String> renamed = new HashMap<>(); // source column (upper) -> target column
        Set<String> dropped = new HashSet<>();
        source.columns().forEach(c -> dropped.add(key(c.name())));

        List<TargetColumn> columns = new ArrayList<>();
        for (RowTransformer.OutputColumn out : rows.outputColumns()) {
            if (out.isComputed()) {
                MappedType mapped = types.map(out.type());
                columns.add(new TargetColumn(
                        out.name(),
                        null,
                        null,
                        mapped,
                        true,
                        false,
                        null,
                        false,
                        true,
                        out.transforms(),
                        mapped.note()));
                continue;
            }
            ColumnMeta column = out.source();
            dropped.remove(key(column.name()));
            renamed.put(key(column.name()), out.name());
            boolean transformed = !out.transforms().isEmpty();
            MappedType mapped = out.typeChanged() ? types.map(out.type()) : types.map(column);
            CanonicalType canonical = mapped.canonical();

            boolean identity = options.identity()
                    && column.autoIncrement()
                    && !transformed
                    && (canonical.kind().isIntegral() || wholeDecimal(canonical));
            if (identity && canonical.kind() == CanonicalKind.DECIMAL) {
                mapped = types.map(CanonicalType.of(CanonicalKind.BIGINT).withNote("Identity column stored as BIGINT"));
            } else if (!identity
                    && !transformed
                    && !out.typeChanged()
                    && wholeDecimal(canonical)
                    && bigintKeys.contains(key(source.name()) + "." + key(column.name()))) {
                mapped = types.map(CanonicalType.of(CanonicalKind.BIGINT)
                        .withNote("Stored as BIGINT, like the identity key it references"));
            }
            String defaultExpression = null;
            String warning = mapped.note();
            if (options.defaults() && !identity && !transformed && column.defaultValue() != null) {
                DefaultTranslator.Result d =
                        DefaultTranslator.translate(column.defaultValue(), canonical.kind(), types.source(), target);
                defaultExpression = d.expression();
                if (d.warning() != null) warning = join(warning, d.warning());
            }
            boolean nullable = column.nullable();
            if (!nullable
                    && out.transforms().stream().anyMatch(t -> t.equals("EMPTY_TO_NULL") || t.equals("NULL_IF"))) {
                nullable = true;
                warning = join(warning, "made nullable because a transform can produce NULL");
            }
            boolean pk = options.primaryKeys() && source.isPrimaryKeyColumn(column.name());
            if (warning != null) warnings.add("Column " + column.name() + ": " + warning);
            columns.add(new TargetColumn(
                    out.name(),
                    column.name(),
                    column.displayType(),
                    mapped,
                    nullable,
                    identity,
                    defaultExpression,
                    pk,
                    false,
                    out.transforms(),
                    warning));
        }

        // ---- primary key
        String pkName = null;
        List<String> pkColumns = List.of();
        if (options.primaryKeys() && source.primaryKey() != null) {
            List<String> mappedPk = new ArrayList<>();
            boolean usable = true;
            for (String col : source.primaryKey().columns()) {
                String t = renamed.get(key(col));
                if (t == null) {
                    warnings.add("Primary key skipped: column " + col + " is excluded");
                    usable = false;
                    break;
                }
                TargetColumn tc = columns.stream()
                        .filter(c -> c.name().equals(t))
                        .findFirst()
                        .orElseThrow();
                if (tc.type().canonical().kind().isLarge()) {
                    warnings.add("Primary key skipped: column " + col + " becomes a large object on "
                            + target.type().label());
                    usable = false;
                    break;
                }
                mappedPk.add(t);
            }
            if (usable) {
                pkColumns = List.copyOf(mappedPk);
                pkName = names.objectName(
                        renamed(source.primaryKey().name(), source.name(), tableName), "PK_" + tableName);
                List<String> finalPk = pkColumns;
                columns.replaceAll(c -> finalPk.contains(c.name()) && c.nullable()
                        ? new TargetColumn(
                                c.name(),
                                c.sourceName(),
                                c.sourceType(),
                                c.type(),
                                false,
                                c.identity(),
                                c.defaultExpression(),
                                true,
                                c.computed(),
                                c.transforms(),
                                c.warning())
                        : c);
            } else {
                columns.replaceAll(c -> c.primaryKey()
                        ? new TargetColumn(
                                c.name(),
                                c.sourceName(),
                                c.sourceType(),
                                c.type(),
                                c.nullable(),
                                c.identity(),
                                c.defaultExpression(),
                                false,
                                c.computed(),
                                c.transforms(),
                                c.warning())
                        : c);
            }
        }

        // ---- indexes
        List<TargetIndex> indexes = new ArrayList<>();
        if (options.indexes()) {
            Set<List<String>> seen = new HashSet<>();
            seen.add(pkColumns);
            for (IndexMeta index : source.indexes()) {
                if (index.hasExpressions()) {
                    warnings.add("Index " + index.name() + " skipped: expression indexes are not translated");
                    continue;
                }
                List<String> cols = new ArrayList<>();
                String problem = null;
                for (String col : index.columns()) {
                    String t = renamed.get(key(col));
                    if (t == null) {
                        problem = "column " + col + " is excluded";
                        break;
                    }
                    TargetColumn tc = columns.stream()
                            .filter(c -> c.name().equals(t))
                            .findFirst()
                            .orElseThrow();
                    if (tc.type().canonical().kind().isLarge()) {
                        problem = "column " + col + " becomes a large object";
                        break;
                    }
                    cols.add(t);
                }
                if (problem != null) {
                    warnings.add("Index " + index.name() + " skipped: " + problem);
                    continue;
                }
                if (!seen.add(cols)) continue; // same columns as the primary key or another index
                indexes.add(new TargetIndex(
                        names.objectName(renamed(index.name(), source.name(), tableName), "IX_" + tableName),
                        index.unique(),
                        cols,
                        index.descending()));
            }
        }

        // ---- foreign keys
        List<TargetForeignKey> foreignKeys = new ArrayList<>();
        if (options.foreignKeys()) {
            for (ForeignKeyMeta fk : source.foreignKeys()) {
                List<String> cols = new ArrayList<>();
                boolean ok = true;
                for (String col : fk.columns()) {
                    String t = renamed.get(key(col));
                    if (t == null) {
                        warnings.add("Foreign key " + fk.name() + " skipped: column " + col + " is excluded");
                        ok = false;
                        break;
                    }
                    cols.add(t);
                }
                if (!ok) continue;
                String refTable = refTableResolver == null ? null : refTableResolver.apply(fk.refTable());
                if (refTable == null) refTable = names.table(fk.refTable());
                foreignKeys.add(new TargetForeignKey(
                        names.objectName(renamed(fk.name(), source.name(), tableName), "FK_" + tableName),
                        cols,
                        targetSchema,
                        refTable,
                        fk.refColumns().stream().map(names::column).toList(),
                        fk.onDelete()));
            }
        }

        if (!dropped.isEmpty() && transformer != null) {
            warnings.add("Excluded columns: "
                    + String.join(", ", dropped.stream().sorted().toList()));
        }
        return new TargetTable(
                targetSchema,
                tableName,
                source.schema(),
                source.name(),
                List.copyOf(columns),
                pkName,
                pkColumns,
                List.copyOf(indexes),
                List.copyOf(foreignKeys),
                List.copyOf(warnings));
    }

    private static String key(String name) {
        return name.toUpperCase(Locale.ROOT);
    }

    /**
     * When a table is copied under another name, constraint and index names that contain the old table name follow
     * the new one ({@code messy_pkey} → {@code messy_strict_pkey}). Such names are unique per schema on most
     * engines, so keeping the old ones would clash with the original table's.
     */
    static String renamed(String objectName, String sourceTable, String targetTable) {
        if (objectName == null || sourceTable.equalsIgnoreCase(targetTable)) return objectName;
        int at = objectName.toUpperCase(Locale.ROOT).indexOf(sourceTable.toUpperCase(Locale.ROOT));
        if (at < 0) return objectName;
        return objectName.substring(0, at) + targetTable + objectName.substring(at + sourceTable.length());
    }

    private static String join(String a, String b) {
        if (a == null || a.isBlank()) return b;
        if (b == null || b.isBlank()) return a;
        return a + "; " + b;
    }
}
