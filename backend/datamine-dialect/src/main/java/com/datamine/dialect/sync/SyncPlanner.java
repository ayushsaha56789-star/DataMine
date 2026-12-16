package com.datamine.dialect.sync;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.ddl.DdlGenerator;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.ddl.TableModelBuilder;
import com.datamine.dialect.ddl.TargetColumn;
import com.datamine.dialect.ddl.TargetForeignKey;
import com.datamine.dialect.ddl.TargetTable;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.dialect.types.TypeMappingRule;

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
 * Compares source tables with what already exists on the target and decides, per table, what to do: create,
 * add missing columns, recreate, skip or nothing. Produces the DDL for each step. Pure logic: the caller reads the
 * metadata and runs the statements.
 *
 * <p>Names on the target are compared exactly (quoted identifiers are case-sensitive on Oracle, PostgreSQL and
 * Db2), and ignoring case on SQL Server, whose default collations ignore case.
 *
 * <p>A missing foreign key never counts as a difference: after a "tables first, keys later" sync the keys are
 * simply added in the key step, and a table is never recreated because of them.
 */
public final class SyncPlanner {

    private final Dialect target;
    private final SyncOptions options;
    private final NameMapper names;
    private final TableModelBuilder builder;
    private final DdlGenerator ddl;
    private final boolean caseInsensitive;

    public SyncPlanner(Dialect source, Dialect target, List<TypeMappingRule> rules, SyncOptions options) {
        this.target = target;
        this.options = options == null ? SyncOptions.defaults() : options;
        this.names = new NameMapper(target, this.options.nameCase());
        this.builder = new TableModelBuilder(new TypeMapper(source, target, rules), names, this.options.ddlOptions());
        this.ddl = new DdlGenerator(target);
        this.caseInsensitive = target.type() == DatabaseType.SQLSERVER;
    }

    /** The name a source table gets on the target. */
    public String targetTableName(String sourceTable) {
        return names.table(sourceTable);
    }

    /** The existing target table a planned name refers to, or null. */
    public String match(String plannedName, Collection<String> existingNames) {
        for (String n : existingNames) if (n.equals(plannedName)) return n;
        if (caseInsensitive) {
            for (String n : existingNames) if (n.equalsIgnoreCase(plannedName)) return n;
        }
        return null;
    }

    /**
     * @param sourceTables     full metadata of the tables to sync
     * @param targetTableNames every table name in the target schema (for "different case" warnings)
     * @param existing         full metadata of the target tables that match planned names, by their actual name
     */
    public SchemaPlan plan(
            List<TableMeta> sourceTables,
            String targetSchema,
            Collection<String> targetTableNames,
            Map<String, ExistingTable> existing) {
        Map<String, String> plannedBySource = new HashMap<>();
        for (TableMeta t : sourceTables) plannedBySource.put(upper(t.name()), names.table(t.name()));
        UnaryOperator<String> refResolver = ref -> plannedBySource.get(upper(ref));
        builder.linkKeys(sourceTables);

        List<Draft> drafts = new ArrayList<>();
        for (TableMeta src : sourceTables) {
            TargetTable model = builder.build(src, targetSchema, null, null, refResolver);
            List<String> warnings = new ArrayList<>(model.warnings());
            if ("VIEW".equals(src.type())) warnings.add(src.name() + " is a view: it becomes a table on the target");
            if (options.includeForeignKeys()) {
                for (ForeignKeyMeta fk : src.foreignKeys()) {
                    if (!plannedBySource.containsKey(upper(fk.refTable()))) {
                        warnings.add("Foreign key " + fk.name() + " points to " + fk.refTable()
                                + ", which is not part of this sync: it must already exist on the target");
                    }
                }
            }
            String existingName = match(model.name(), existing.keySet());
            if (existingName == null) {
                targetTableNames.stream()
                        .filter(n -> n.equalsIgnoreCase(model.name()) && !n.equals(model.name()))
                        .findFirst()
                        .ifPresent(clash -> warnings.add("The target already has a table named " + clash
                                + " (different case); a separate table " + model.name() + " is created"));
                drafts.add(new Draft(
                        src, model, null, TargetStatus.MISSING, PlanAction.CREATE, warnings, List.of(), List.of()));
                continue;
            }
            ExistingTable ex = existing.get(existingName);
            List<String> differences = new ArrayList<>();
            List<TargetColumn> missing = new ArrayList<>();
            compare(model, ex.table(), differences, missing);
            TargetStatus status = differences.isEmpty() ? TargetStatus.EXISTS_MATCH : TargetStatus.EXISTS_DIFF;
            PlanAction action = status == TargetStatus.EXISTS_MATCH
                    ? PlanAction.NONE
                    : switch (options.existingTableStrategy()) {
                        case SKIP -> PlanAction.SKIP;
                        case ALTER_ADD_COLUMNS -> missing.isEmpty() ? PlanAction.NONE : PlanAction.ALTER;
                        case DROP_AND_CREATE -> PlanAction.RECREATE;
                    };
            drafts.add(new Draft(src, model, ex, status, action, warnings, differences, missing));
        }

        Set<String> rebuilt = new HashSet<>();
        for (Draft d : drafts) {
            if (d.action() == PlanAction.CREATE || d.action() == PlanAction.RECREATE)
                rebuilt.add(upper(d.model().name()));
        }

        List<KeyStatement> keyDrops = new ArrayList<>();
        Set<String> droppedKeys = new HashSet<>();
        List<KeyStatement> keyAdds = new ArrayList<>();
        List<TablePlan> tables = new ArrayList<>();
        for (Draft d : drafts) {
            TargetTable model = d.model();
            List<String> statements = new ArrayList<>();
            List<String> warnings = d.warnings();
            switch (d.action()) {
                case CREATE -> {
                    statements.add(ddl.createTable(model));
                    statements.addAll(ddl.createIndexes(model));
                    addKeys(model, model.name(), null, keyAdds);
                }
                case RECREATE -> {
                    TableMeta old = d.existing().table();
                    List<String> lost = new ArrayList<>();
                    for (ReferencingKey rk : d.existing().referencedBy()) {
                        if (rk.table().equalsIgnoreCase(old.name()) && sameSchema(rk.schema(), targetSchema)) continue;
                        String child = target.qualify(rk.schema(), rk.table());
                        if (droppedKeys.add(upper(
                                rk.schema() + "." + rk.table() + "." + rk.key().name()))) {
                            keyDrops.add(new KeyStatement(
                                    rk.table(),
                                    target.dropForeignKey(child, rk.key().name())));
                        }
                        boolean childRebuilt =
                                sameSchema(rk.schema(), targetSchema) && rebuilt.contains(upper(rk.table()));
                        if (childRebuilt) continue; // its keys are generated again with it
                        List<String> refColumns = new ArrayList<>();
                        for (String col : rk.key().refColumns()) {
                            model.column(col).ifPresent(c -> refColumns.add(c.name()));
                        }
                        if (refColumns.size() != rk.key().refColumns().size()) {
                            warnings.add("Foreign key " + rk.key().name() + " on " + rk.table() + " cannot be added"
                                    + " again: the columns it points to no longer exist on " + model.name());
                            continue;
                        }
                        keyAdds.add(new KeyStatement(
                                rk.table(),
                                target.addForeignKey(
                                        child,
                                        rk.key().name(),
                                        rk.key().columns(),
                                        target.qualify(targetSchema, model.name()),
                                        refColumns,
                                        rk.key().onDelete())));
                        lost.add(rk.table() + "." + rk.key().name());
                    }
                    warnings.add("Recreating " + model.name() + " deletes all of its rows");
                    if (!lost.isEmpty()) {
                        warnings.add("Recreating " + model.name() + " first removes foreign keys that point to it ("
                                + String.join(", ", lost) + "). They are added again in the foreign-key step, which"
                                + " fails while those tables hold rows that point to " + model.name());
                    }
                    statements.add(target.dropTable(target.qualify(targetSchema, old.name())));
                    statements.add(ddl.createTable(model));
                    statements.addAll(ddl.createIndexes(model));
                    addKeys(model, model.name(), null, keyAdds);
                }
                case ALTER -> {
                    String table = d.existing().table().name();
                    for (TargetColumn c : d.missing()) {
                        statements.add(target.addColumn(
                                target.qualify(targetSchema, table),
                                target.columnDefinition(
                                        target.quote(c.name()),
                                        c.type().definition(),
                                        c.defaultExpression(),
                                        false,
                                        true)));
                        if (!c.nullable()) {
                            warnings.add("Column " + c.name() + " is added as nullable because the table may already"
                                    + " hold rows");
                        }
                        if (c.identity()) {
                            warnings.add("Column " + c.name() + " is added without identity because the table"
                                    + " already exists");
                        }
                    }
                    addKeys(model, table, d.existing().table().foreignKeys(), keyAdds);
                }
                case NONE ->
                    addKeys(
                            model,
                            d.existing().table().name(),
                            d.existing().table().foreignKeys(),
                            keyAdds);
                case SKIP -> {
                    // the user chose to leave existing tables alone
                }
            }
            tables.add(new TablePlan(
                    d.source().name(),
                    d.existing() != null && d.action() != PlanAction.RECREATE
                            ? d.existing().table().name()
                            : model.name(),
                    d.status(),
                    d.action(),
                    model.columns().stream().map(SyncPlanner::columnPlan).toList(),
                    List.copyOf(statements),
                    List.copyOf(warnings),
                    List.copyOf(d.differences())));
        }
        return new SchemaPlan(List.copyOf(tables), List.copyOf(keyDrops), List.copyOf(keyAdds));
    }

    private record Draft(
            TableMeta source,
            TargetTable model,
            ExistingTable existing,
            TargetStatus status,
            PlanAction action,
            List<String> warnings,
            List<String> differences,
            List<TargetColumn> missing) {}

    /**
     * The source's foreign keys for {@code tableName}: all of them for a new table, only those the existing table
     * lacks (same columns to the same table) otherwise.
     */
    private void addKeys(
            TargetTable model, String tableName, List<ForeignKeyMeta> existingKeys, List<KeyStatement> out) {
        if (!options.includeForeignKeys()) return;
        for (TargetForeignKey fk : model.foreignKeys()) {
            if (existingKeys != null && existingKeys.stream().anyMatch(e -> sameKey(e, fk))) continue;
            out.add(new KeyStatement(
                    tableName,
                    target.addForeignKey(
                            target.qualify(model.schema(), tableName),
                            fk.name(),
                            fk.columns(),
                            target.qualify(fk.refSchema(), fk.refTable()),
                            fk.refColumns(),
                            fk.onDelete())));
        }
    }

    private static boolean sameKey(ForeignKeyMeta existing, TargetForeignKey planned) {
        return existing.refTable().equalsIgnoreCase(planned.refTable())
                && upperAll(existing.columns()).equals(upperAll(planned.columns()));
    }

    /** Fills {@code differences} (columns and primary key only) and {@code missing} (columns to add). */
    private void compare(TargetTable model, TableMeta existing, List<String> differences, List<TargetColumn> missing) {
        Set<String> matched = new HashSet<>();
        for (TargetColumn c : model.columns()) {
            ColumnMeta e = findColumn(existing, c.name());
            if (e == null) {
                missing.add(c);
                differences.add("Column " + c.name() + " is missing");
                continue;
            }
            matched.add(e.name());
            String have = target.fromCanonical(target.toCanonical(e)).definition();
            String want = c.type().definition();
            if (!normalize(have).equals(normalize(want))) {
                differences.add("Column " + c.name() + ": type is " + have + " here, the source needs " + want);
            }
            if (e.nullable() != c.nullable()) {
                differences.add("Column " + c.name()
                        + (e.nullable()
                                ? ": allows NULL here, the source does not"
                                : ": is NOT NULL here, the source allows NULL"));
            }
        }
        for (ColumnMeta e : existing.columns()) {
            if (!matched.contains(e.name())) {
                differences.add("Column " + e.name() + " exists only on the target (it is kept)");
            }
        }
        if (options.includePrimaryKeys()) {
            List<String> have = existing.primaryKey() == null
                    ? List.of()
                    : existing.primaryKey().columns();
            List<String> want = model.primaryKeyColumns();
            boolean same = caseInsensitive ? upperAll(have).equals(upperAll(want)) : have.equals(want);
            if (!same) {
                differences.add("Primary key: (" + String.join(", ", have) + ") here, the source has ("
                        + String.join(", ", want) + ")");
            }
        }
    }

    private ColumnMeta findColumn(TableMeta table, String name) {
        for (ColumnMeta c : table.columns()) if (c.name().equals(name)) return c;
        if (caseInsensitive) {
            for (ColumnMeta c : table.columns()) if (c.name().equalsIgnoreCase(name)) return c;
        }
        return null;
    }

    private static ColumnPlan columnPlan(TargetColumn c) {
        return new ColumnPlan(
                c.sourceName(),
                c.name(),
                c.sourceType(),
                c.type().definition(),
                c.nullable(),
                c.primaryKey(),
                c.identity(),
                c.defaultExpression(),
                c.warning(),
                c.type().ruleApplied());
    }

    private static boolean sameSchema(String a, String b) {
        return a == null || b == null || a.equalsIgnoreCase(b);
    }

    private static String normalize(String type) {
        return type.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static List<String> upperAll(List<String> names) {
        return names.stream().map(SyncPlanner::upper).toList();
    }

    private static String upper(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT);
    }
}
