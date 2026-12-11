package com.datamine.dialect.ddl;

import java.util.List;

public record TargetForeignKey(
        String name,
        List<String> columns,
        String refSchema,
        String refTable,
        List<String> refColumns,
        String onDelete) {}
