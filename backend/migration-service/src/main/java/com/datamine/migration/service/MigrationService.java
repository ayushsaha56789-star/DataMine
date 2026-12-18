package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.sync.KeyStatement;
import com.datamine.migration.batch.MigrationJobFactory;
import com.datamine.migration.batch.RunContext;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationRun;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.MigrationDtos.DayRows;
import com.datamine.migration.dto.MigrationDtos.LogDto;
import com.datamine.migration.dto.MigrationDtos.MigrationDetail;
import com.datamine.migration.dto.MigrationDtos.MigrationRequest;
import com.datamine.migration.dto.MigrationDtos.MigrationSummary;
import com.datamine.migration.dto.MigrationDtos.RunDto;
import com.datamine.migration.dto.MigrationDtos.StatsDto;
import com.datamine.migration.repository.MigrationLogRepository;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.MigrationRunRepository;
import com.datamine.migration.repository.ScheduleRepository;
import com.datamine.migration.repository.WatchRepository;

import jakarta.persistence.criteria.Predicate;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobExecutionNotRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.NoSuchJobExecutionException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Migrations: define, start (fresh run), restart (resume), stop, delete, list, statistics and logs. Starting and
 * restarting fetch the connection credentials for the signed-in user and launch the job in the background.
 */
@Service
public class MigrationService {

    private final MigrationRepository migrations;
    private final MigrationLogRepository logs;
    private final MigrationDefinitions definitions;
    private final MigrationViews views;
    private final MigrationJobFactory jobs;
    private final JobOperator jobOperator;
    private final ConnectionDirectory directory;
    private final RuleClient ruleClient;
    private final SpecJson json;
    private final JdbcSessions sessions;
    private final MigrationLogger logger;
    private final AuditLogger audit;
    private final RunHistory history;
    private final MigrationRunRepository runs;
    private final ScheduleService schedules;
    private final ScheduleRepository scheduleRows;
    private final WatchRepository watches;
    private final Notifier notifier;
    private final CompareService compares;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final Clock clock;

    public MigrationService(
            MigrationRepository migrations,
            MigrationLogRepository logs,
            MigrationDefinitions definitions,
            MigrationViews views,
            MigrationJobFactory jobs,
            JobOperator jobOperator,
            ConnectionDirectory directory,
            RuleClient ruleClient,
            SpecJson json,
            JdbcSessions sessions,
            MigrationLogger logger,
            AuditLogger audit,
            RunHistory history,
            MigrationRunRepository runs,
            ScheduleService schedules,
            ScheduleRepository scheduleRows,
            WatchRepository watches,
            Notifier notifier,
            CompareService compares,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.migrations = migrations;
        this.logs = logs;
        this.definitions = definitions;
        this.views = views;
        this.jobs = jobs;
        this.jobOperator = jobOperator;
        this.directory = directory;
        this.ruleClient = ruleClient;
        this.json = json;
        this.sessions = sessions;
        this.logger = logger;
        this.audit = audit;
        this.history = history;
        this.runs = runs;
        this.schedules = schedules;
        this.scheduleRows = scheduleRows;
        this.watches = watches;
        this.notifier = notifier;
        this.compares = compares;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
    }

    // ------------------------------------------------------------------ define

    public MigrationDetail create(MigrationRequest request) {
        ConnectionCredentials source =
                directory.get(request.sourceConnectionId().trim());
        ConnectionCredentials target =
                directory.get(request.targetConnectionId().trim());
        Migration migration = definitions.define(request, source, target, CurrentUser.username(), clock.instant());
        Long id = tx.execute(s -> migrations.saveAndFlush(migration).getId());
        audit.success(
                "MIGRATION_CREATE",
                migration.getName(),
                migration.getTables().size() + " tables, " + source.name() + "." + migration.getSourceSchema() + " → "
                        + target.name() + "." + migration.getTargetSchema());
        logger.info(
                id,
                null,
                "Created by " + CurrentUser.username() + " with "
                        + migration.getTables().size() + " tables");
        if (Boolean.TRUE.equals(request.startNow())) return launch(id, false, source, target, RunTrigger.MANUAL);
        return get(id);
    }

    // ------------------------------------------------------------------ run control

    public MigrationDetail start(Long id) {
        return start(id, RunTrigger.MANUAL);
    }

    /**
     * A run started by the migration's schedule. The caller has put the schedule owner's token into the security
     * context, so credentials are fetched, and the run is recorded, as the owner.
     */
    public MigrationDetail startScheduled(Long id) {
        return start(id, RunTrigger.SCHEDULE);
    }

    private MigrationDetail start(Long id, RunTrigger trigger) {
        Migration m = read(id);
        if (!MigrationStatus.STARTABLE.contains(m.getStatus())) {
            throw ApiException.conflict(
                    "The migration is " + m.getStatus() + "; it can be started when it is not" + " queued or running");
        }
        checkNoCompare(id);
        return launch(
                id, false, credentials(m.getSourceConnectionId()), credentials(m.getTargetConnectionId()), trigger);
    }

    public MigrationDetail restart(Long id) {
        Migration m = read(id);
        if (!MigrationStatus.RESUMABLE.contains(m.getStatus()) || m.getRun() < 1) {
            throw ApiException.conflict("Only a failed or stopped run can be resumed (this one is " + m.getStatus()
                    + "); use start for a fresh run");
        }
        checkNoCompare(id);
        return launch(
                id,
                true,
                credentials(m.getSourceConnectionId()),
                credentials(m.getTargetConnectionId()),
                RunTrigger.MANUAL);
    }

    private MigrationDetail launch(
            Long id, boolean resume, ConnectionCredentials source, ConnectionCredentials target, RunTrigger trigger) {
        RuleClient.Rules rules = ruleClient.fetch();
        String user = CurrentUser.username();
        RunContext ctx = tx.execute(s -> {
            Migration m = find(id);
            boolean allowed = resume
                    ? MigrationStatus.RESUMABLE.contains(m.getStatus())
                    : MigrationStatus.STARTABLE.contains(m.getStatus());
            if (!allowed) throw ApiException.conflict("The migration is " + m.getStatus() + " now");
            checkNoCompare(id);
            if (resume) m.beginResume(user);
            else m.beginRun(user);
            migrations.saveAndFlush(m);
            if (resume) history.resumed(m, clock.instant());
            else history.begun(m, trigger, clock.instant());
            return RunContexts.of(m, source, target, rules, trigger, m.getStartedBy(), json);
        });
        try {
            Job job = jobs.build(ctx);
            JobExecution execution = jobOperator.start(job, MigrationJobFactory.parameters(id, ctx.run()));
            migrations.setJobExecution(id, execution.getId());
        } catch (Exception e) {
            String message = e instanceof JobInstanceAlreadyCompleteException
                    ? "This run already finished; use start for a fresh run"
                    : "The job could not be started: " + ConnectionTester.describe(e);
            tx.executeWithoutResult(s -> find(id).fail(message, clock.instant()));
            history.ended(id, ctx.run(), MigrationStatus.FAILED, clock.instant(), 0, message, 0);
            logger.error(id, null, message);
            throw new ApiException(HttpStatus.CONFLICT, message);
        }
        audit.success(
                resume ? "MIGRATION_RESTART" : "MIGRATION_START",
                ctx.name(),
                "run " + ctx.run() + ", attempt " + ctx.attempt()
                        + (trigger == RunTrigger.SCHEDULE ? ", by its schedule" : ""));
        return get(id);
    }

    public MigrationDetail stop(Long id) {
        Migration m = read(id);
        if (m.getStatus() != MigrationStatus.QUEUED && m.getStatus() != MigrationStatus.RUNNING) {
            throw ApiException.conflict(
                    "Only a queued or running migration can be stopped (this one is " + m.getStatus() + ")");
        }
        migrations.transition(id, List.of(MigrationStatus.QUEUED, MigrationStatus.RUNNING), MigrationStatus.STOPPING);
        Long execution = m.getJobExecutionId();
        boolean signalled = false;
        if (execution != null) {
            try {
                signalled = jobOperator.stop(execution);
            } catch (JobExecutionNotRunningException | NoSuchJobExecutionException e) {
                signalled = false;
            }
        }
        history.stopRequested(id, m.getRun(), CurrentUser.username());
        logger.warn(
                id,
                null,
                "Stop requested by " + CurrentUser.username() + ": running tables stop after their current chunk");
        if (!signalled && execution == null) {
            // Still waiting for a free slot: no job will end it, so it ends here.
            Instant now = clock.instant();
            migrations.finish(id, MigrationStatus.STOPPED, now, null);
            history.ended(id, m.getRun(), MigrationStatus.STOPPED, now, 0, null, m.getWarnings());
            notifier.runEnded(id, m.getRun(), MigrationStatus.STOPPED);
        }
        audit.success("MIGRATION_STOP", m.getName(), "run " + m.getRun());
        return get(id);
    }

    public void delete(Long id) {
        Migration current = read(id);
        if (current.getStatus().isActive()) {
            throw ApiException.conflict("Stop the migration before deleting it (it is " + current.getStatus() + ")");
        }
        if (compares.running(id)) {
            throw ApiException.conflict("A data compare of this migration is running; stop it before deleting");
        }
        restorePendingKeys(current);
        String name = tx.execute(s -> {
            Migration m = find(id);
            if (m.getStatus().isActive()) throw ApiException.conflict("The migration is " + m.getStatus() + " now");
            logs.deleteByMigration(id);
            runs.deleteByMigration(id);
            scheduleRows.deleteByMigration(id);
            watches.deleteByMigration(id);
            compares.deleteForMigration(id);
            migrations.delete(m);
            return m.getName();
        });
        audit.success("MIGRATION_DELETE", name, null);
    }

    /**
     * A run that did not finish may have left foreign keys of existing target tables removed. Before the migration
     * (and with it the record of those keys) is deleted, they are added back; if that fails, nothing is deleted.
     */
    private void restorePendingKeys(Migration m) {
        List<KeyStatement> pending = json.keys(m.getPendingKeysJson());
        if (pending.isEmpty()) return;
        ConnectionCredentials target = credentials(m.getTargetConnectionId());
        List<String> failed = new ArrayList<>();
        try (Connection c = sessions.openForRequest(target)) {
            for (KeyStatement key : pending) {
                try (Statement st = c.createStatement()) {
                    st.execute(key.sql());
                    logger.info(m.getId(), key.table(), "Foreign key restored before deleting: " + key.sql());
                } catch (SQLException e) {
                    failed.add(key.sql() + " (" + ConnectionTester.describe(e) + ")");
                }
            }
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(target, e);
        }
        if (!failed.isEmpty()) {
            migrations.setPendingKeys(
                    m.getId(),
                    json.write(pending.stream()
                            .filter(k -> failed.stream().anyMatch(f -> f.startsWith(k.sql())))
                            .toList()));
            throw ApiException.conflict("This migration removed foreign keys that could not be added back, so it was"
                    + " not deleted. Fix the data or add them yourself: " + String.join("; ", failed));
        }
        migrations.setPendingKeys(m.getId(), null);
    }

    // ------------------------------------------------------------------ incremental copies

    private record Reset(String migration, String what, String table) {}

    /**
     * The next run reads every row again: all incremental tables of the migration, or the one given. For when the
     * target was emptied, or the source reloaded with older values.
     */
    public MigrationDetail resetIncremental(Long id, Long tableId) {
        Reset reset = tx.execute(s -> {
            Migration m = find(id);
            if (m.getStatus().isActive()) {
                throw ApiException.conflict("Wait until the run has finished (the migration is " + m.getStatus() + ")");
            }
            List<TableTask> chosen = m.getTables().stream()
                    .filter(t -> t.getIncrementalColumn() != null)
                    .filter(t -> tableId == null || t.getId().equals(tableId))
                    .toList();
            if (chosen.isEmpty()) {
                if (tableId != null) throw ApiException.notFound("Incremental table", tableId);
                throw ApiException.conflict("This migration has no incremental tables");
            }
            chosen.forEach(TableTask::resetMark);
            String table = tableId == null ? null : chosen.getFirst().getSourceTable();
            return new Reset(m.getName(), table == null ? chosen.size() + " table(s)" : table, table);
        });
        logger.info(
                id,
                reset.table(),
                "Incremental copy reset by " + CurrentUser.username() + ": the next run reads "
                        + (reset.table() == null ? "every incremental table" : "this table") + " from the start");
        audit.success("MIGRATION_RESET_INCREMENTAL", reset.migration(), reset.what());
        return get(id);
    }

    // ------------------------------------------------------------------ reading

    public MigrationDetail get(Long id) {
        String me = CurrentUser.username();
        return readOnly.execute(s -> views.detail(
                find(id),
                schedules.forMigration(id),
                me != null && watches.existsByMigrationIdAndUsername(id, me),
                (int) watches.countByMigrationId(id),
                compares.latest(id)));
    }

    /** The run history, newest first. */
    public PageResponse<RunDto> runs(Long id, Integer page, Integer size) {
        return readOnly.execute(s -> {
            find(id);
            Page<MigrationRun> found = runs.findByMigrationIdOrderByStartedAtDescIdDesc(
                    id, PageResponse.request(page, size, Sort.unsorted()));
            return PageResponse.of(found, views::run);
        });
    }

    /**
     * @param engine migrations from or to this engine
     * @param connection migrations from or to this connection (its id)
     */
    public PageResponse<MigrationSummary> list(
            String status, String search, String engine, String connection, Integer page, Integer size) {
        MigrationStatus wanted = parseStatus(status);
        DatabaseType onEngine = parseEngine(engine);
        String onConnection = connection == null || connection.isBlank() ? null : connection.trim();
        String q =
                search == null || search.isBlank() ? null : "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
        Specification<Migration> spec = (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (wanted != null) where.add(cb.equal(root.get("status"), wanted));
            if (onEngine != null) {
                where.add(
                        cb.or(cb.equal(root.get("sourceType"), onEngine), cb.equal(root.get("targetType"), onEngine)));
            }
            if (onConnection != null) {
                where.add(cb.or(
                        cb.equal(root.get("sourceConnectionId"), onConnection),
                        cb.equal(root.get("targetConnectionId"), onConnection)));
            }
            if (q != null) {
                where.add(cb.or(
                        cb.like(cb.lower(root.get("name")), q),
                        cb.like(cb.lower(root.get("sourceConnectionName")), q),
                        cb.like(cb.lower(root.get("targetConnectionName")), q),
                        cb.like(cb.lower(root.get("sourceSchema")), q),
                        cb.like(cb.lower(root.get("targetSchema")), q)));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
        Sort newest = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        return readOnly.execute(s -> {
            Page<Migration> found = migrations.findAll(spec, PageResponse.request(page, size, newest));
            Map<Long, Instant> next = schedules.nextRuns(
                    found.getContent().stream().map(Migration::getId).toList());
            return PageResponse.of(found, m -> views.summary(m, next.get(m.getId())));
        });
    }

    public StatsDto stats() {
        return readOnly.execute(s -> {
            List<Migration> all = migrations.findAll();
            long running = all.stream().filter(m -> m.getStatus().isActive()).count();
            long completed = all.stream()
                    .filter(m -> m.getStatus() == MigrationStatus.COMPLETED
                            || m.getStatus() == MigrationStatus.COMPLETED_WITH_WARNINGS)
                    .count();
            long failed = all.stream()
                    .filter(m -> m.getStatus() == MigrationStatus.FAILED)
                    .count();
            long stopped = all.stream()
                    .filter(m -> m.getStatus() == MigrationStatus.STOPPED)
                    .count();
            long rows = all.stream()
                    .flatMap(m -> m.getTables().stream())
                    .mapToLong(TableTask::getRowsWritten)
                    .sum();
            long finished = completed + failed + stopped;
            double successRate = finished == 0 ? 0 : Math.round(completed * 1000.0 / finished) / 10.0;

            LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
            Map<LocalDate, long[]> days = new LinkedHashMap<>();
            for (int i = 13; i >= 0; i--) days.put(today.minusDays(i), new long[2]);
            for (Migration m : all) {
                if (m.getEndedAt() == null) continue;
                long[] day = days.get(LocalDate.ofInstant(m.getEndedAt(), ZoneOffset.UTC));
                if (day == null) continue;
                day[0] += m.getTables().stream()
                        .mapToLong(TableTask::getRowsWritten)
                        .sum();
                day[1]++;
            }
            List<DayRows> perDay = days.entrySet().stream()
                    .map(e -> new DayRows(e.getKey(), e.getValue()[0], e.getValue()[1]))
                    .toList();
            Map<DatabaseType, Long> byTarget = new EnumMap<>(DatabaseType.class);
            all.forEach(m -> byTarget.merge(m.getTargetType(), 1L, Long::sum));
            List<MigrationSummary> recent = all.stream()
                    .sorted(Comparator.comparing(Migration::getCreatedAt).reversed())
                    .limit(5)
                    .map(views::summary)
                    .toList();
            return new StatsDto(
                    all.size(), running, completed, failed, stopped, rows, successRate, perDay, byTarget, recent);
        });
    }

    public List<LogDto> logs(Long id, Long afterId) {
        read(id);
        return logs.findTop500ByMigrationIdAndIdGreaterThanOrderByIdAsc(id, afterId == null ? 0L : afterId).stream()
                .map(l -> new LogDto(l.getId(), l.getTimestamp(), l.getLevel(), l.getTable(), l.getMessage()))
                .toList();
    }

    // ------------------------------------------------------------------ helpers

    /** A run would change the target while a data compare reads it. */
    private void checkNoCompare(Long id) {
        if (compares.running(id)) {
            throw ApiException.conflict("A data compare of this migration is running; wait for it or stop it");
        }
    }

    private ConnectionCredentials credentials(String connectionId) {
        return RunContexts.credentials(directory, connectionId);
    }

    private Migration read(Long id) {
        return readOnly.execute(s -> find(id));
    }

    private Migration find(Long id) {
        return migrations.findById(id).orElseThrow(() -> ApiException.notFound("Migration", id));
    }

    private static MigrationStatus parseStatus(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return MigrationStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown status '" + value.trim() + "'");
        }
    }

    private static DatabaseType parseEngine(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return DatabaseType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(
                    "Unknown engine '" + value.trim() + "': use ORACLE, SQLSERVER, POSTGRESQL or DB2");
        }
    }
}
