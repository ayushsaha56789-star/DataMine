package com.datamine.dialect.transform;

import java.util.Map;

/**
 * One step of a column's transform chain, as sent by the UI. Only the parameters the {@link TransformType} uses are read.
 */
public record TransformSpec(
        String type,
        String value,
        String find,
        String replace,
        Boolean regex,
        Integer start,
        Integer length,
        String side,
        String padChar,
        Integer keepFirst,
        Integer keepLast,
        String maskChar,
        String salt,
        Integer scale,
        String operator,
        String operand,
        String pattern,
        String outputType,
        String trueValues,
        String fromZone,
        String toZone,
        Map<String, String> mapping,
        String defaultValue) {

    /** Convenience for code and tests: a transform with no parameters. */
    public static TransformSpec of(String type) {
        return new TransformSpec(
                type, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }
}
