package com.datamine.dialect.transform;

import java.util.List;

/**
 * How one source column is written to the target. Columns without a mapping are copied as they are.
 *
 * @param target         target column name (null = derived from the source name)
 * @param include        false drops the column
 * @param targetDataType portable type that overrides the mapped type, e.g. {@code VARCHAR(200)}
 */
public record ColumnMappingSpec(
        String source, String target, Boolean include, String targetDataType, List<TransformSpec> transforms) {

    public boolean included() {
        return include == null || include;
    }

    public List<TransformSpec> transformList() {
        return transforms == null ? List.of() : transforms;
    }
}
