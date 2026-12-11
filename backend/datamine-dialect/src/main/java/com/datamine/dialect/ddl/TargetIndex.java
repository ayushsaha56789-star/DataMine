package com.datamine.dialect.ddl;

import java.util.List;

public record TargetIndex(String name, boolean unique, List<String> columns, List<Boolean> descending) {}
