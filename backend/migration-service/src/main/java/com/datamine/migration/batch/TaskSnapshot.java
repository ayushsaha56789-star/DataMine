package com.datamine.migration.batch;

import com.datamine.dialect.transform.ColumnMappingSpec;
import com.datamine.dialect.transform.ComputedColumnSpec;

import java.util.List;

/** One table's settings, copied when a run is launched. */
public record TaskSnapshot(
        long id,
        String sourceTable,
        String targetTable,
        String whereClause,
        Long rowLimit,
        List<ColumnMappingSpec> columns,
        List<ComputedColumnSpec> computed,
        boolean largeColumns) {}
