package com.datamine.dialect.types;

/**
 * A canonical type rendered for a target engine.
 *
 * @param definition  DDL type, e.g. {@code VARCHAR2(100 CHAR)}
 * @param canonical   the canonical type it came from (drives value conversion)
 * @param lossy       values may lose precision/range/semantics
 * @param note        explanation for users (null when exact)
 * @param ruleApplied a custom mapping rule produced the definition
 */
public record MappedType(String definition, CanonicalType canonical, boolean lossy, String note, boolean ruleApplied) {

    public static MappedType exact(String definition, CanonicalType canonical) {
        return new MappedType(definition, canonical, false, canonical.note(), false);
    }

    public static MappedType noted(String definition, CanonicalType canonical, String why) {
        return new MappedType(definition, canonical, false, join(canonical.note(), why), false);
    }

    public static MappedType lossy(String definition, CanonicalType canonical, String why) {
        return new MappedType(definition, canonical, true, join(canonical.note(), why), false);
    }

    private static String join(String a, String b) {
        if (a == null || a.isBlank()) return b;
        if (b == null || b.isBlank()) return a;
        return a + "; " + b;
    }
}
