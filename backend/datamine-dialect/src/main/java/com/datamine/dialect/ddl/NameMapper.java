package com.datamine.dialect.ddl;

import com.datamine.dialect.Dialect;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Spells table, column and constraint names for a target: applies the {@link NameCase}, shortens names that are too long
 * (keeping them unique with a hash suffix) and de-duplicates constraint/index names, which must be unique per schema.
 * One instance per plan or migration (it remembers the object names it handed out).
 */
public final class NameMapper {

    private final Dialect target;
    private final NameCase nameCase;
    private final Set<String> objectNames = new HashSet<>();

    public NameMapper(Dialect target, NameCase nameCase) {
        this.target = target;
        this.nameCase = nameCase == null ? NameCase.TARGET_DEFAULT : nameCase;
    }

    public String table(String sourceName) {
        return fit(applyCase(sourceName));
    }

    public String column(String sourceName) {
        return fit(applyCase(sourceName));
    }

    /** Constraint or index name; unique within this mapper. */
    public String objectName(String sourceName, String fallback) {
        String base = fit(applyCase(
                sourceName == null || sourceName.isBlank() || sourceName.startsWith("SYS_") ? fallback : sourceName));
        String candidate = base;
        int n = 2;
        while (!objectNames.add(candidate.toUpperCase(Locale.ROOT))) {
            String suffix = "_" + n++;
            candidate = (base.length() + suffix.length() > target.maxIdentifierLength()
                            ? base.substring(0, target.maxIdentifierLength() - suffix.length())
                            : base)
                    + suffix;
        }
        return candidate;
    }

    private String applyCase(String name) {
        NameCase effective = nameCase;
        if (effective == NameCase.TARGET_DEFAULT) {
            effective = switch (target.identifierCase()) {
                case UPPER -> NameCase.UPPER;
                case LOWER -> NameCase.LOWER;
                case PRESERVE -> NameCase.PRESERVE;
            };
        }
        return switch (effective) {
            case UPPER -> name.toUpperCase(Locale.ROOT);
            case LOWER -> name.toLowerCase(Locale.ROOT);
            default -> name;
        };
    }

    private String fit(String name) {
        int max = target.maxIdentifierLength();
        if (name.length() <= max) return name;
        CRC32 crc = new CRC32();
        crc.update(name.getBytes(StandardCharsets.UTF_8));
        String hash = String.format("%08x", crc.getValue());
        if (Character.isUpperCase(name.charAt(0))) hash = hash.toUpperCase(Locale.ROOT);
        return name.substring(0, max - 9) + "_" + hash;
    }
}
