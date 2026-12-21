package com.datamine.common.retention;

import java.util.List;

/**
 * What one kind of record is, and how to find it once it is older than its setting allows. A service declares its
 * rules as beans; how long each is kept is the setting {@code datamine.retention.keep.<name>}.
 *
 * @param name  the setting's name, for example {@code audit}
 * @param label what the System page calls it, for example "Audit trail"
 * @param rows  the tables, removed in this order
 */
public record RetentionRule(String name, String label, List<Rows> rows) {

    public RetentionRule {
        rows = List.copyOf(rows);
        if (!name.matches("[a-z][a-z-]*")) throw new IllegalArgumentException("Rule name: " + name);
        if (rows.isEmpty()) throw new IllegalArgumentException(name + ": no rows");
    }

    public static RetentionRule of(String name, String label, Rows... rows) {
        return new RetentionRule(name, label, List.of(rows));
    }
}
