package com.datamine.dialect.sync;

/** How one source column appears on the target. {@code defaultValue} is the target's DEFAULT expression. */
public record ColumnPlan(
        String sourceName,
        String targetName,
        String sourceType,
        String targetType,
        boolean nullable,
        boolean primaryKey,
        boolean identity,
        String defaultValue,
        String warning,
        boolean ruleApplied) {}
