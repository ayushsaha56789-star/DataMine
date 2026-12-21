package com.datamine.common.retention;

import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * How long each kind of record is kept, when the nightly clean-up runs, and where it archives what it removes.
 *
 * <ul>
 *   <li>{@code datamine.retention.keep.<rule>}: see {@link Keep}; a rule without a setting keeps its records
 *       forever.
 *   <li>{@code datamine.retention.at}: the time of day ({@code 03:30}) in this computer's time zone, or {@code off}
 *       for clean-ups only when an administrator starts one.
 *   <li>{@code datamine.retention.archive}: off to remove without archiving.
 *   <li>{@code datamine.retention.archive-dir}: the archive's folder (each service writes into a folder of its own).
 * </ul>
 */
public record RetentionSettings(Map<String, Keep> keep, LocalTime at, boolean archive, Path archiveDir, ZoneId zone) {

    public RetentionSettings {
        keep = Map.copyOf(keep);
    }

    public Keep keep(String rule) {
        return keep.getOrDefault(rule, Keep.FOREVER);
    }

    public static RetentionSettings from(Environment env, List<RetentionRule> rules) {
        Map<String, Keep> keep = new LinkedHashMap<>();
        for (RetentionRule rule : rules) {
            String key = "datamine.retention.keep." + rule.name();
            String value = env.getProperty(key);
            if (value != null) keep.put(rule.name(), Keep.parse(setting(rule.name()), value));
        }
        String at = env.getProperty("datamine.retention.at", "03:30").trim();
        LocalTime time = null;
        if (!at.equalsIgnoreCase("off") && !at.equalsIgnoreCase("never")) {
            try {
                time = LocalTime.parse(at.length() == 4 ? "0" + at : at);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(
                        "DATAMINE_CLEANUP_AT is '" + at + "': write a time of day such as 03:30, or off");
            }
        }
        boolean archive = env.getProperty("datamine.retention.archive", Boolean.class, true);
        Path dir = Path.of(env.getProperty("datamine.retention.archive-dir", "./.runtime/data/archive"))
                .toAbsolutePath()
                .normalize();
        return new RetentionSettings(keep, time, archive, dir, ZoneId.systemDefault());
    }

    /** The environment variable people set: {@code DATAMINE_KEEP_AUDIT} for the rule {@code audit}. */
    static String setting(String rule) {
        return "DATAMINE_KEEP_" + rule.replace('-', '_').toUpperCase(Locale.ROOT);
    }
}
