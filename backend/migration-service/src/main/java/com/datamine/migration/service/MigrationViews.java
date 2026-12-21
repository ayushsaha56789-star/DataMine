package com.datamine.migration.service;

import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationRun;
import com.datamine.migration.domain.RunOutcome;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.CompareDtos.ComparisonSummary;
import com.datamine.migration.dto.MigrationDtos.MigrationDetail;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.dto.MigrationDtos.MigrationSummary;
import com.datamine.migration.dto.MigrationDtos.RunDto;
import com.datamine.migration.dto.MigrationDtos.ScheduleDto;
import com.datamine.migration.dto.MigrationDtos.TableTaskDto;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Turns migrations into API views: progress, durations and rows per second are computed here. */
@Component
public class MigrationViews {

    private final SpecJson json;
    private final Clock clock;

    public MigrationViews(SpecJson json, Clock clock) {
        this.json = json;
        this.clock = clock;
    }

    public MigrationSummary summary(Migration m) {
        return summary(m, null);
    }

    /** With the time the migration's schedule runs it next (null: no schedule, or switched off). */
    public MigrationSummary summary(Migration m, Instant nextRunAt) {
        Totals t = totals(m);
        return new MigrationSummary(
                m.getId(),
                m.getName(),
                m.getStatus(),
                m.getSourceType(),
                m.getSourceConnectionName(),
                m.getSourceSchema(),
                m.getTargetType(),
                m.getTargetConnectionName(),
                m.getTargetSchema(),
                m.getTables().size(),
                t.completed(),
                t.total(),
                t.written(),
                t.progress(),
                m.getAttempt(),
                m.getCreatedBy(),
                m.getCreatedAt(),
                m.getStartedAt(),
                m.getEndedAt(),
                duration(m.getStartedAt(), m.getEndedAt()),
                nextRunAt);
    }

    public MigrationDetail detail(
            Migration m, ScheduleDto schedule, boolean watching, int watchers, ComparisonSummary comparison) {
        Totals t = totals(m);
        Long duration = duration(m.getStartedAt(), m.getEndedAt());
        Double rate = duration == null || duration == 0 ? null : round(t.written() * 1000.0 / duration);
        return new MigrationDetail(
                m.getId(),
                m.getName(),
                m.getStatus(),
                m.getSourceType(),
                m.getSourceConnectionName(),
                m.getSourceSchema(),
                m.getTargetType(),
                m.getTargetConnectionName(),
                m.getTargetSchema(),
                m.getTables().size(),
                t.completed(),
                t.total(),
                t.written(),
                t.progress(),
                m.getAttempt(),
                m.getCreatedBy(),
                m.getCreatedAt(),
                m.getStartedAt(),
                m.getEndedAt(),
                duration,
                m.getDescription(),
                m.getSourceConnectionId(),
                m.getTargetConnectionId(),
                MigrationOptionsDto.from(m.getOptions()),
                m.getRun(),
                m.getStartedBy(),
                t.read(),
                t.skipped(),
                t.updated(),
                rate,
                m.getWarnings(),
                m.getErrorMessage(),
                m.getTables().stream().map(this::table).toList(),
                schedule,
                watching,
                watchers,
                comparison);
    }

    public RunDto run(MigrationRun r) {
        Long duration;
        if (r.getRun() == null) duration = null; // a schedule time without a run
        else if (r.getOutcome() == RunOutcome.RUNNING) duration = duration(r.getStartedAt(), null);
        else duration = r.getActiveMs();
        return new RunDto(
                r.getId(),
                r.getRun(),
                r.getAttempts(),
                r.getTrigger(),
                r.getStartedBy(),
                r.getStartedAt(),
                r.getEndedAt(),
                duration,
                r.getOutcome(),
                r.getRowsRead(),
                r.getRowsWritten(),
                Math.max(0, r.getRowsWritten() - r.getRowsUpdated()),
                r.getRowsUpdated(),
                r.getRowsSkipped(),
                r.getTableCount(),
                r.getTablesCompleted(),
                r.getWarnings(),
                r.getMessage(),
                r.getTraceId());
    }

    public TableTaskDto table(TableTask t) {
        Long duration = duration(t.getStartedAt(), t.getEndedAt());
        Double rate = duration == null || duration == 0
                ? null
                : round(Math.max(0, t.getRowsWritten() - t.getRowsAtStart()) * 1000.0 / duration);
        return new TableTaskDto(
                t.getId(),
                t.getSourceTable(),
                t.getTargetTable(),
                t.getWhereClause(),
                t.getRowLimit(),
                json.tree(t.getColumnsJson()),
                json.tree(t.getComputedJson()),
                t.getIncrementalColumn(),
                t.getLastMark(),
                t.isWindowed() ? t.getWindowFrom() : null,
                t.isWindowed() ? t.getWindowTo() : null,
                t.getStatus(),
                t.getRowsTotal(),
                t.getRowsRead(),
                t.getRowsWritten(),
                t.getRowsSkipped(),
                t.getRowsInserted(),
                t.getRowsUpdated(),
                progress(t),
                rate,
                t.getStartedAt(),
                t.getEndedAt(),
                duration,
                t.getErrorMessage(),
                t.getValidation(),
                t.getTargetRowCount());
    }

    private record Totals(
            int completed, long total, long read, long written, long skipped, long updated, double progress) {}

    private static Totals totals(Migration m) {
        List<TableTask> tables = m.getTables();
        int completed = (int) tables.stream()
                .filter(t -> t.getStatus() == TableStatus.COMPLETED)
                .count();
        long total = tables.stream().mapToLong(TableTask::getRowsTotal).sum();
        long read = tables.stream().mapToLong(TableTask::getRowsRead).sum();
        long written = tables.stream().mapToLong(TableTask::getRowsWritten).sum();
        long skipped = tables.stream().mapToLong(TableTask::getRowsSkipped).sum();
        long updated = tables.stream().mapToLong(TableTask::getRowsUpdated).sum();
        double progress;
        if (total > 0) progress = Math.min(100, (written + skipped) * 100.0 / total);
        else progress = tables.isEmpty() ? 0 : completed * 100.0 / tables.size();
        return new Totals(completed, total, read, written, skipped, updated, round(progress));
    }

    private static double progress(TableTask t) {
        if (t.getStatus() == TableStatus.COMPLETED) return 100;
        if (t.getRowsTotal() <= 0) return 0;
        return round(Math.min(100, (t.getRowsWritten() + t.getRowsSkipped()) * 100.0 / t.getRowsTotal()));
    }

    private Long duration(Instant start, Instant end) {
        if (start == null) return null;
        return Duration.between(start, end == null ? clock.instant() : end).toMillis();
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
