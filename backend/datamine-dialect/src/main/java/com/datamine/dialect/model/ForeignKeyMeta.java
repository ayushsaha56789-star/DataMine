package com.datamine.dialect.model;

import java.util.List;

/** {@code onDelete} is NO_ACTION, CASCADE, SET_NULL, RESTRICT or SET_DEFAULT. */
public record ForeignKeyMeta(
        String name,
        List<String> columns,
        String refSchema,
        String refTable,
        List<String> refColumns,
        String onDelete) {}
