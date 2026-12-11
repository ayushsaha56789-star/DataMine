package com.datamine.dialect.types;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.model.ColumnMeta;

import java.util.List;

/** Maps source columns to target DDL types: custom rules first, then the built-in canonical mapping. */
public final class TypeMapper {

    private final Dialect source;
    private final Dialect target;
    private final List<TypeMappingRule> rules;

    public TypeMapper(Dialect source, Dialect target, List<TypeMappingRule> rules) {
        this.source = source;
        this.target = target;
        this.rules = rules == null ? List.of() : List.copyOf(rules);
    }

    public Dialect source() {
        return source;
    }

    public Dialect target() {
        return target;
    }

    public CanonicalType canonical(ColumnMeta column) {
        return source.toCanonical(column);
    }

    public MappedType map(ColumnMeta column) {
        CanonicalType canonical = source.toCanonical(column);
        for (TypeMappingRule rule : rules) {
            if (rule.matches(source.type(), column, target.type())) {
                return new MappedType(rule.render(column), canonical, false, "Custom mapping rule", true);
            }
        }
        return target.fromCanonical(canonical);
    }

    public MappedType map(CanonicalType canonical) {
        return target.fromCanonical(canonical);
    }
}
