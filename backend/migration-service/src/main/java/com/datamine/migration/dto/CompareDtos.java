package com.datamine.migration.dto;

import com.datamine.migration.domain.CompareMethod;
import com.datamine.migration.domain.CompareSample;
import com.datamine.migration.domain.CompareStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Response bodies of a migration's data compares ({@code /api/migrations/{id}/comparisons}). */
public final class CompareDtos {

    private CompareDtos() {}

    /**
     * A data compare without its tables. While it runs, the totals add up the tables compared so far and
     * {@code progress} (0 to 100) counts tables, the current one by its rows.
     *
     * @param run      the migration's run the target was left by (0: never run)
     * @param afterRun part of a run (the option to compare after every run), not started by hand
     */
    public record ComparisonSummary(
            Long id,
            Long migrationId,
            int run,
            boolean afterRun,
            CompareStatus status,
            String startedBy,
            Instant startedAt,
            Instant endedAt,
            Long durationMs,
            int tableCount,
            int tablesDone,
            int tablesEqual,
            int tablesDifferent,
            int tablesFailed,
            long rowsCompared,
            long rowsMatching,
            long rowsMissing,
            long rowsDifferent,
            long rowsExtra,
            long rowsSkipped,
            double progress,
            String message) {}

    /**
     * One table of a data compare.
     *
     * @param method  KEYS (row by row, matched on the primary key) or COUNT (numbers of rows only); null before it
     *                starts
     * @param columns differences per target column
     * @param samples the first rows found wrong (50 different rows, 20 missing and 20 extra ones)
     */
    public record ComparisonTableDto(
            Long id,
            String sourceTable,
            String targetTable,
            CompareMethod method,
            CompareStatus status,
            long sourceRows,
            long targetRows,
            long rowsRead,
            long matching,
            long missing,
            long different,
            long extra,
            long skipped,
            double progress,
            Map<String, Long> columns,
            List<CompareSample> samples,
            String message,
            Instant startedAt,
            Instant endedAt,
            Long durationMs) {}

    /** @param valuesHidden the samples show keys and columns, not values (seeing values needs CONNECTION_USE) */
    public record ComparisonDetail(
            ComparisonSummary comparison, List<ComparisonTableDto> tables, boolean valuesHidden) {}
}
