package com.datamine.dialect.ddl;

/** Which parts of a source table are recreated on the target. */
public record DdlOptions(
        boolean primaryKeys, boolean indexes, boolean foreignKeys, boolean defaults, boolean identity) {

    public static DdlOptions all() {
        return new DdlOptions(true, true, true, true, true);
    }
}
