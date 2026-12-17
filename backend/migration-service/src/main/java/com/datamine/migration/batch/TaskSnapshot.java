package com.datamine.migration.batch;

import com.datamine.dialect.transform.ColumnMappingSpec;
import com.datamine.dialect.transform.ComputedColumnSpec;

import java.util.List;

/**
 * One table's settings, copied when a run is launched.
 *
 * @param incrementalColumn the growing column of an incremental copy, null for full copies
 * @param lastMark          the highest value of that column the last completed copy reached, null for none
 */
public record TaskSnapshot(
        long id,
        String sourceTable,
        String targetTable,
        String whereClause,
        Long rowLimit,
        List<ColumnMappingSpec> columns,
        List<ComputedColumnSpec> computed,
        boolean largeColumns,
        String incrementalColumn,
        String lastMark) {

    public boolean incremental() {
        return incrementalColumn != null;
    }
}
