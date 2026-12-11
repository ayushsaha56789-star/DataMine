package com.datamine.dialect.sync;

import java.util.List;

/**
 * The plan for one source table.
 *
 * @param statements  what applying it runs, in order (foreign keys are separate, see {@link SchemaPlan})
 * @param differences how an existing target table differs (empty when it is missing or matches)
 */
public record TablePlan(
        String sourceTable,
        String targetTable,
        TargetStatus targetStatus,
        PlanAction action,
        List<ColumnPlan> columns,
        List<String> statements,
        List<String> warnings,
        List<String> differences) {}
