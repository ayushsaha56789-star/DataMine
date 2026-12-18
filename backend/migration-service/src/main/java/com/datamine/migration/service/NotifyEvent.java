package com.datamine.migration.service;

import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.RunTrigger;

import java.time.Instant;

/**
 * One event, as messages and webhooks describe it. {@code path} is the page in the UI ({@code /migrations/42});
 * webhooks get it as a full link. {@code run} and {@code schedule} are null when they do not apply.
 */
public record NotifyEvent(
        String id,
        EventType type,
        Instant at,
        String title,
        String message,
        String path,
        MigrationFacts migration,
        RunFacts run,
        ScheduleFacts schedule) {

    public record MigrationFacts(Long id, String name, String source, String target) {}

    public record RunFacts(
            int number,
            RunTrigger trigger,
            String startedBy,
            String status,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            long rowsRead,
            long rowsWritten,
            long rowsInserted,
            long rowsUpdated,
            long rowsSkipped,
            int tables,
            int tablesCompleted,
            int warnings) {}

    public record ScheduleFacts(String description, String owner, Instant dueAt) {}
}
