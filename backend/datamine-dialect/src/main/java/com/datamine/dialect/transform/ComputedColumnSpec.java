package com.datamine.dialect.transform;

/**
 * A target column that does not exist in the source.
 *
 * @param kind  CONSTANT, NOW, UUID or TEMPLATE
 * @param value the constant, or the template with {@code {SOURCE_COLUMN}} placeholders
 */
public record ComputedColumnSpec(String target, String dataType, String kind, String value) {}
