package com.datamine.dialect.ddl;

import com.datamine.dialect.types.MappedType;

import java.util.List;

/**
 * A column as it will exist on the target.
 *
 * @param sourceName        null for computed columns
 * @param sourceType        native source type for display (null for computed columns)
 * @param defaultExpression target SQL for the DEFAULT clause, or null
 * @param transforms        transform names applied to the values (display only)
 */
public record TargetColumn(
        String name,
        String sourceName,
        String sourceType,
        MappedType type,
        boolean nullable,
        boolean identity,
        String defaultExpression,
        boolean primaryKey,
        boolean computed,
        List<String> transforms,
        String warning) {}
