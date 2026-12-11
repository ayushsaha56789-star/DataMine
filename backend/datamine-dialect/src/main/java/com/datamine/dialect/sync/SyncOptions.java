package com.datamine.dialect.sync;

import com.datamine.dialect.ddl.DdlOptions;
import com.datamine.dialect.ddl.NameCase;

/** Settings of a schema sync. */
public record SyncOptions(
        NameCase nameCase,
        boolean includePrimaryKeys,
        boolean includeIndexes,
        boolean includeForeignKeys,
        boolean includeDefaults,
        boolean includeIdentity,
        ExistingTableStrategy existingTableStrategy) {

    public SyncOptions {
        if (nameCase == null) nameCase = NameCase.TARGET_DEFAULT;
        if (existingTableStrategy == null) existingTableStrategy = ExistingTableStrategy.ALTER_ADD_COLUMNS;
    }

    public static SyncOptions defaults() {
        return new SyncOptions(NameCase.TARGET_DEFAULT, true, true, true, true, true, null);
    }

    public DdlOptions ddlOptions() {
        return new DdlOptions(includePrimaryKeys, includeIndexes, includeForeignKeys, includeDefaults, includeIdentity);
    }
}
