package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationSchedule;
import com.datamine.migration.dto.MigrationDtos.ScheduleDto;
import com.datamine.migration.dto.MigrationDtos.ScheduleItem;
import com.datamine.migration.dto.MigrationDtos.SchedulePreview;
import com.datamine.migration.dto.MigrationDtos.ScheduleRequest;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.ScheduleRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Schedules of migrations: checked and previewed before they are saved, one per migration. Whoever saves a schedule
 * (also to switch it on or off) becomes its owner: its runs start with that user's permissions.
 */
@Service
public class ScheduleService {

    /** How many coming times a preview and a schedule show. */
    public static final int UPCOMING = 5;

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ScheduleRepository schedules;
    private final MigrationRepository migrations;
    private final MigrationLogger logger;
    private final AuditLogger audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final Clock clock;

    public ScheduleService(
            ScheduleRepository schedules,
            MigrationRepository migrations,
            MigrationLogger logger,
            AuditLogger audit,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.schedules = schedules;
        this.migrations = migrations;
        this.logger = logger;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
    }

    public SchedulePreview preview(ScheduleRequest request) {
        Instant now = clock.instant();
        ScheduleRules.Rule rule = compile(request, now);
        return new SchedulePreview(
                rule.cron(), rule.description(), rule.zone().getId(), ScheduleRules.iso(rule.upcoming(now, UPCOMING)));
    }

    private record Saved(String migration, MigrationSchedule schedule, boolean created) {}

    public ScheduleDto save(Long migrationId, ScheduleRequest request) {
        Instant now = clock.instant();
        ScheduleRules.Rule rule = compile(request, now);
        boolean enabled = request.enabled() == null || request.enabled();
        String user = CurrentUser.username();
        Saved saved = tx.execute(st -> {
            Migration m =
                    migrations.findById(migrationId).orElseThrow(() -> ApiException.notFound("Migration", migrationId));
            MigrationSchedule s = schedules.findByMigrationId(migrationId).orElse(null);
            boolean created = s == null;
            if (created) s = new MigrationSchedule(migrationId);
            s.define(
                    enabled,
                    rule.kind(),
                    rule.everyHours(),
                    rule.minute(),
                    rule.time(),
                    rule.daysText(),
                    rule.dayOfMonth(),
                    rule.cronInput(),
                    rule.cron(),
                    rule.zone().getId(),
                    user,
                    now,
                    rule.next(now));
            return new Saved(m.getName(), schedules.saveAndFlush(s), created);
        });
        List<ZonedDateTime> next = rule.upcoming(now, 1);
        String when = !enabled
                ? " (switched off)"
                : next.isEmpty()
                        ? ""
                        : "; next run " + next.getFirst().format(WHEN) + " "
                                + rule.zone().getId();
        logger.info(
                migrationId,
                null,
                "Schedule " + (saved.created() ? "added" : "saved") + " by " + user + ": " + rule.description() + when
                        + ". Its runs start as " + user + ".");
        audit.success("SCHEDULE_SAVE", saved.migration(), rule.description() + (enabled ? "" : " (switched off)"));
        return view(saved.schedule());
    }

    public void delete(Long migrationId) {
        String name = tx.execute(st -> {
            Migration m =
                    migrations.findById(migrationId).orElseThrow(() -> ApiException.notFound("Migration", migrationId));
            if (schedules.deleteByMigration(migrationId) == 0) {
                throw ApiException.notFound("Schedule of migration", migrationId);
            }
            return m.getName();
        });
        logger.info(migrationId, null, "Schedule removed by " + CurrentUser.username());
        audit.success("SCHEDULE_DELETE", name, null);
    }

    public ScheduleDto forMigration(Long migrationId) {
        return schedules.findByMigrationId(migrationId).map(this::view).orElse(null);
    }

    /** Next run of each scheduled migration among {@code migrationIds} (switched-off schedules are left out). */
    public Map<Long, Instant> nextRuns(Collection<Long> migrationIds) {
        if (migrationIds.isEmpty()) return Map.of();
        Map<Long, Instant> next = new HashMap<>();
        for (MigrationSchedule s : schedules.findByMigrationIdIn(migrationIds)) {
            if (s.isEnabled() && s.getNextRunAt() != null) next.put(s.getMigrationId(), s.getNextRunAt());
        }
        return next;
    }

    /** Every schedule: the ones switched on by their next run, then the others by name. */
    public List<ScheduleItem> list() {
        return readOnly.execute(st -> {
            List<MigrationSchedule> all = schedules.findAll();
            Map<Long, Migration> byId =
                    migrations
                            .findAllById(all.stream()
                                    .map(MigrationSchedule::getMigrationId)
                                    .toList())
                            .stream()
                            .collect(Collectors.toMap(Migration::getId, Function.identity()));
            return all.stream()
                    .filter(s -> byId.containsKey(s.getMigrationId()))
                    .sorted(Comparator.comparing((MigrationSchedule s) -> s.isEnabled() ? 0 : 1)
                            .thenComparing(
                                    MigrationSchedule::getNextRunAt, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(s -> byId.get(s.getMigrationId()).getName(), String.CASE_INSENSITIVE_ORDER))
                    .map(s -> {
                        Migration m = byId.get(s.getMigrationId());
                        return new ScheduleItem(
                                m.getId(),
                                m.getName(),
                                m.getStatus(),
                                m.getSourceType(),
                                m.getSourceConnectionName(),
                                m.getTargetType(),
                                m.getTargetConnectionName(),
                                view(s));
                    })
                    .toList();
        });
    }

    public ScheduleDto view(MigrationSchedule s) {
        ScheduleRules.Rule rule = rule(s, clock.instant());
        List<String> next = rule == null || !s.isEnabled()
                ? List.of()
                : ScheduleRules.iso(rule.upcoming(clock.instant(), UPCOMING));
        return new ScheduleDto(
                s.isEnabled(),
                s.getKind(),
                s.getEveryHours(),
                s.getMinute(),
                s.getTime(),
                ScheduleRules.dayList(s.getDays()),
                s.getDayOfMonth(),
                s.getCronInput(),
                s.getCron(),
                s.getTimeZone(),
                rule == null ? "The rule is no longer valid: save the schedule again" : rule.description(),
                s.getOwner(),
                s.isEnabled() ? s.getNextRunAt() : null,
                next,
                s.getLastRunAt(),
                s.getLastResult(),
                s.getLastMessage(),
                s.getPausedReason(),
                s.getUpdatedBy(),
                s.getUpdatedAt());
    }

    /** The stored rule, compiled again; null when it no longer compiles (a time zone that disappeared). */
    static ScheduleRules.Rule rule(MigrationSchedule s, Instant now) {
        return ScheduleRules.compile(
                s.getKind(),
                s.getEveryHours(),
                s.getMinute(),
                s.getTime(),
                ScheduleRules.dayList(s.getDays()),
                s.getDayOfMonth(),
                s.getCronInput(),
                s.getTimeZone(),
                now,
                new LinkedHashMap<>());
    }

    private static ScheduleRules.Rule compile(ScheduleRequest request, Instant now) {
        if (request == null) throw ApiException.badRequest("The schedule is missing");
        Map<String, String> errors = new LinkedHashMap<>();
        ScheduleRules.Rule rule = ScheduleRules.compile(
                request.kind(),
                request.everyHours(),
                request.minute(),
                request.time(),
                request.days(),
                request.dayOfMonth(),
                request.cron(),
                request.timeZone(),
                now,
                errors);
        if (rule == null) throw ApiException.invalid(errors);
        return rule;
    }
}
