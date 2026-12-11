package com.datamine.dialect.model;

import java.util.List;

/**
 * @param columns column names in index order; an entry is {@code null} for expression (function-based) parts
 * @param descending parallel to {@code columns}
 */
public record IndexMeta(String name, boolean unique, List<String> columns, List<Boolean> descending) {

    public boolean hasExpressions() {
        return columns.stream().anyMatch(c -> c == null || c.contains("(") || c.startsWith("SYS_NC"));
    }
}
