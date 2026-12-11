package com.datamine.dialect.sync;

import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;

import java.util.List;

/**
 * A table that already exists on the target.
 *
 * @param referencedBy foreign keys of other tables that point to it; only needed when it may be recreated
 */
public record ExistingTable(TableMeta table, List<ReferencingKey> referencedBy) {

    public ExistingTable {
        referencedBy = referencedBy == null ? List.of() : List.copyOf(referencedBy);
    }
}
