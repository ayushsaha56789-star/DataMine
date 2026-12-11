package com.datamine.dialect.transform;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;

/**
 * Turns source rows into target rows for one table: drops, renames and retypes columns, runs transform chains and fills
 * computed columns. Built once per table (all settings are validated here), then {@link #apply} runs per row.
 * Thread-safe once constructed.
 */
public final class RowTransformer {

    /** A target column and where its value comes from. */
    public record OutputColumn(
            String name,
            ColumnMeta source,
            CanonicalType type,
            boolean typeChanged,
            List<String> transforms,
            ComputedColumnSpec computed) {

        public boolean isComputed() {
            return computed != null;
        }
    }

    private enum ComputedKind {
        CONSTANT,
        NOW,
        UUID,
        TEMPLATE
    }

    private final List<ColumnMeta> readColumns;
    private final List<OutputColumn> outputs;
    private final int[] sourceIndex;
    private final List<List<Transforms.Compiled>> chains;
    private final List<ComputedKind> computedKinds;
    private final boolean needsRowMap;
    private final boolean passthrough;

    /**
     * @param sourceColumns columns of the source table, in table order
     * @param canonicalOf   canonical type of a source column (the source dialect's mapping)
     * @param defaultName   target name for a source column that is not renamed (applies the name-case rule)
     * @param mappings      column settings, may be null/empty
     * @param computed      computed columns, may be null/empty
     * @throws IllegalArgumentException when a setting is invalid (unknown column, bad type, missing parameter, ...)
     */
    public RowTransformer(
            List<ColumnMeta> sourceColumns,
            Function<ColumnMeta, CanonicalType> canonicalOf,
            Function<String, String> defaultName,
            List<ColumnMappingSpec> mappings,
            List<ComputedColumnSpec> computed) {
        Map<String, ColumnMeta> byName = new LinkedHashMap<>();
        sourceColumns.forEach(c -> byName.put(key(c.name()), c));

        Map<String, ColumnMappingSpec> mappingBySource = new HashMap<>();
        for (ColumnMappingSpec m : mappings == null ? List.<ColumnMappingSpec>of() : mappings) {
            if (m.source() == null || m.source().isBlank())
                throw new IllegalArgumentException("A column setting has no source column");
            if (!byName.containsKey(key(m.source()))) {
                throw new IllegalArgumentException("Column '" + m.source() + "' does not exist in the source table");
            }
            if (mappingBySource.put(key(m.source()), m) != null) {
                throw new IllegalArgumentException("Column '" + m.source() + "' has more than one setting");
            }
        }

        List<OutputColumn> out = new ArrayList<>();
        List<List<Transforms.Compiled>> chainList = new ArrayList<>();
        List<ComputedKind> kinds = new ArrayList<>();
        Set<String> referenced = new HashSet<>();
        boolean changed = false;

        for (ColumnMeta column : sourceColumns) {
            ColumnMappingSpec m = mappingBySource.get(key(column.name()));
            if (m != null && !m.included()) {
                changed = true;
                continue;
            }
            String name = m != null && m.target() != null && !m.target().isBlank()
                    ? m.target().trim()
                    : defaultName.apply(column.name());
            List<Transforms.Compiled> chain = new ArrayList<>();
            List<String> names = new ArrayList<>();
            CanonicalType original = canonicalOf.apply(column);
            CanonicalType type = original;
            if (m != null) {
                for (TransformSpec spec : m.transformList()) {
                    Transforms.Compiled compiled;
                    try {
                        compiled = Transforms.compile(spec);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("Column " + column.name() + " → " + e.getMessage(), e);
                    }
                    chain.add(compiled);
                    names.add(compiled.type().name());
                    type = compiled.outputType(type);
                }
                if (m.targetDataType() != null && !m.targetDataType().isBlank()) {
                    try {
                        type = CanonicalType.parse(m.targetDataType());
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("Column " + column.name() + " → " + e.getMessage(), e);
                    }
                }
                changed |= !chain.isEmpty() || !name.equals(defaultName.apply(column.name()));
            }
            boolean typeChanged = !type.equals(original);
            changed |= typeChanged;
            out.add(new OutputColumn(name, column, type, typeChanged, List.copyOf(names), null));
            chainList.add(List.copyOf(chain));
            kinds.add(null);
        }

        for (ComputedColumnSpec c : computed == null ? List.<ComputedColumnSpec>of() : computed) {
            if (c.target() == null || c.target().isBlank())
                throw new IllegalArgumentException("A computed column has no name");
            ComputedKind kind;
            try {
                kind = ComputedKind.valueOf(
                        c.kind() == null ? "CONSTANT" : c.kind().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "Computed column " + c.target() + ": unknown kind '" + c.kind() + "'");
            }
            if (kind == ComputedKind.TEMPLATE) {
                if (c.value() == null || c.value().isBlank()) {
                    throw new IllegalArgumentException("Computed column " + c.target() + ": the template is empty");
                }
                Matcher matcher = Transforms.PLACEHOLDER.matcher(c.value());
                while (matcher.find()) {
                    String ref = key(matcher.group(1));
                    if (!byName.containsKey(ref)) {
                        throw new IllegalArgumentException(
                                "Computed column " + c.target() + ": unknown column {" + matcher.group(1) + "}");
                    }
                    referenced.add(ref);
                }
            }
            CanonicalType type;
            try {
                type = c.dataType() != null && !c.dataType().isBlank()
                        ? CanonicalType.parse(c.dataType())
                        : switch (kind) {
                            case NOW -> CanonicalType.temporal(CanonicalKind.TIMESTAMP, 6);
                            case UUID -> CanonicalType.of(CanonicalKind.UUID);
                            default -> CanonicalType.sized(CanonicalKind.VARCHAR, 255);
                        };
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Computed column " + c.target() + ": " + e.getMessage(), e);
            }
            out.add(new OutputColumn(c.target().trim(), null, type, true, List.of(kind.name()), c));
            chainList.add(List.of());
            kinds.add(kind);
            changed = true;
        }

        Set<String> seen = new HashSet<>();
        for (OutputColumn o : out) {
            if (!seen.add(key(o.name())))
                throw new IllegalArgumentException("Target column '" + o.name() + "' appears twice");
        }
        if (out.isEmpty()) throw new IllegalArgumentException("Every column is excluded; at least one must remain");

        List<ColumnMeta> read = new ArrayList<>();
        Map<String, Integer> readIndex = new HashMap<>();
        for (ColumnMeta column : sourceColumns) {
            boolean included = out.stream().anyMatch(o -> o.source() == column);
            if (included || referenced.contains(key(column.name()))) {
                readIndex.put(key(column.name()), read.size());
                read.add(column);
            }
        }
        int[] index = new int[out.size()];
        for (int i = 0; i < out.size(); i++) {
            index[i] = out.get(i).isComputed()
                    ? -1
                    : readIndex.get(key(out.get(i).source().name()));
        }

        this.readColumns = List.copyOf(read);
        this.outputs = List.copyOf(out);
        this.sourceIndex = index;
        this.chains = List.copyOf(chainList);
        this.computedKinds = kinds;
        this.needsRowMap = !referenced.isEmpty();
        this.passthrough = !changed;
    }

    /** Copies every column as is. */
    public static RowTransformer identity(
            List<ColumnMeta> sourceColumns,
            Function<ColumnMeta, CanonicalType> canonicalOf,
            Function<String, String> defaultName) {
        return new RowTransformer(sourceColumns, canonicalOf, defaultName, null, null);
    }

    /** Source columns to SELECT, in this order. */
    public List<ColumnMeta> readColumns() {
        return readColumns;
    }

    public List<OutputColumn> outputColumns() {
        return outputs;
    }

    /** True when nothing is renamed, dropped, retyped, transformed or computed. */
    public boolean isPassthrough() {
        return passthrough;
    }

    /**
     * @param row values aligned with {@link #readColumns()}
     * @return values aligned with {@link #outputColumns()}
     * @throws TransformException with a message naming the column and transform
     */
    public Object[] apply(Object[] row) {
        if (passthrough) return row;
        Map<String, Object> rowMap = null;
        if (needsRowMap) {
            rowMap = new HashMap<>();
            for (int i = 0; i < readColumns.size(); i++)
                rowMap.put(key(readColumns.get(i).name()), row[i]);
        }
        Object[] result = new Object[outputs.size()];
        for (int i = 0; i < outputs.size(); i++) {
            OutputColumn column = outputs.get(i);
            if (column.isComputed()) {
                result[i] = switch (computedKinds.get(i)) {
                    case CONSTANT -> column.computed().value();
                    case NOW -> new Timestamp(System.currentTimeMillis());
                    case UUID -> UUID.randomUUID().toString();
                    case TEMPLATE -> Transforms.renderTemplate(column.computed().value(), rowMap);
                };
                continue;
            }
            Object value = row[sourceIndex[i]];
            for (Transforms.Compiled transform : chains.get(i)) {
                try {
                    value = transform.apply(value);
                } catch (RuntimeException e) {
                    String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    throw new TransformException(
                            transform.type().name() + " on " + column.source().name() + ": " + reason, e);
                }
            }
            result[i] = value;
        }
        return result;
    }

    private static String key(String name) {
        return name.trim().toUpperCase(Locale.ROOT);
    }
}
