package com.datamine.dialect.sync;

import java.util.List;

/**
 * A complete sync plan. Applying everything runs, in this order: {@code foreignKeyDrops} (keys of other tables
 * that point to a table about to be recreated), each table's statements, then {@code foreignKeys}.
 */
public record SchemaPlan(List<TablePlan> tables, List<KeyStatement> foreignKeyDrops, List<KeyStatement> foreignKeys) {

    public long count(PlanAction action) {
        return tables.stream().filter(t -> t.action() == action).count();
    }

    public int warningCount() {
        return tables.stream().mapToInt(t -> t.warnings().size()).sum();
    }

    public int statementCount() {
        return foreignKeyDrops.size()
                + tables.stream().mapToInt(t -> t.statements().size()).sum()
                + foreignKeys.size();
    }
}
