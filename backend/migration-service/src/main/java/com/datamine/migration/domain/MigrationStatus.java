package com.datamine.migration.domain;

import java.util.EnumSet;
import java.util.Set;

/** Where a migration is in its life. */
public enum MigrationStatus {
    DRAFT,
    QUEUED,
    RUNNING,
    STOPPING,
    STOPPED,
    COMPLETED,
    COMPLETED_WITH_WARNINGS,
    FAILED;

    public static final Set<MigrationStatus> ACTIVE = EnumSet.of(QUEUED, RUNNING, STOPPING);

    /** A fresh run may begin from these. */
    public static final Set<MigrationStatus> STARTABLE =
            EnumSet.of(DRAFT, COMPLETED, COMPLETED_WITH_WARNINGS, FAILED, STOPPED);

    /** A run may be resumed from these. */
    public static final Set<MigrationStatus> RESUMABLE = EnumSet.of(FAILED, STOPPED);

    public boolean isActive() {
        return ACTIVE.contains(this);
    }
}
