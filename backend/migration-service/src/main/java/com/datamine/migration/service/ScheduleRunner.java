package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.security.Permission;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationSchedule;
import com.datamine.migration.domain.RunOutcome;
import com.datamine.migration.domain.ScheduleResult;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.ScheduleRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Starts the runs of due schedules, every {@code datamine.migration.schedule-poll} (15 s). A due run starts as the
 * schedule's owner: auth-service gives a token for one minute with the owner's permissions as they are now, and the
 * run goes through the same start as a person's. What happens each time is kept in the schedule and in the run
 * history:
 * <ul>
 *   <li>the previous run is still going: this time is skipped (never two runs at once);
 *   <li>the owner can no longer run the migration (removed, disabled, a permission lost) or three times in a row
 *       did not start: the schedule is switched off with the reason, until someone saves it again;
 *   <li>auth-service or connection-service does not answer: the run waits and is tried at every check, for up to
 *       {@code schedule-retry} (10 minutes);
 *   <li>a time missed while the service was down runs once, at the first check after it starts.
 * </ul>
 */
@Component
public class ScheduleRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ScheduleRunner.class);

    /** What the owner must still be allowed to do for a run to start. */
    static final List<Permission> NEEDED = List.of(Permission.MIGRATION_RUN, Permission.CONNECTION_USE);

    static final int FAILURES_BEFORE_PAUSE = 3;

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ScheduleRepository schedules;
    private final MigrationRepository migrations;
    private final MigrationService migrationService;
    private final CompareService compares;
    private final RunAsClient runAs;
    private final RunHistory history;
    private final Notifier notifier;
    private final MigrationLogger logger;
    private final AuditLogger audit;
    private final JwtDecoder jwtDecoder;
    private final JwtAuthenticationConverter authentication;
    private final MigrationProperties properties;
    private final TransactionTemplate tx;
    private final Clock clock;

    private ScheduledExecutorService executor;
    private volatile boolean running;

    public ScheduleRunner(
            ScheduleRepository schedules,
            MigrationRepository migrations,
            MigrationService migrationService,
            CompareService compares,
            RunAsClient runAs,
            RunHistory history,
            Notifier notifier,
            MigrationLogger logger,
            AuditLogger audit,
            JwtDecoder jwtDecoder,
            JwtAuthenticationConverter authentication,
            MigrationProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.schedules = schedules;
        this.migrations = migrations;
        this.migrationService = migrationService;
        this.compares = compares;
        this.runAs = runAs;
        this.history = history;
        this.notifier = notifier;
        this.logger = logger;
        this.audit = audit;
        this.jwtDecoder = jwtDecoder;
        this.authentication = authentication;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void start() {
        Duration poll = properties.schedulePoll();
        running = true;
        if (poll == null || poll.isZero() || poll.isNegative()) {
            log.info("Schedules are switched off for this instance (datamine.migration.schedule-poll is 0)");
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "schedules");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::check, poll.toMillis(), poll.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Checking schedules every {} s", poll.toSeconds());
    }

    @Override
    public void stop() {
        running = false;
        if (executor != null) executor.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Starts after everything else (the web server included) and stops first. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 1000;
    }

    private void check() {
        try {
            tick();
        } catch (Throwable e) {
            log.warn("Checking the schedules failed: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ due runs

    /** Handles every due schedule now; returns how many were handled. Public for tests. */
    public int tick() {
        Instant now = clock.instant();
        int handled = 0;
        for (Long id : schedules.due(now)) {
            try {
                if (handle(id, now)) handled++;
            } catch (RuntimeException e) {
                log.warn("Schedule {} could not be handled: {}", id, e.toString());
            }
        }
        return handled;
    }

    private boolean handle(Long scheduleId, Instant now) {
        MigrationSchedule s = schedules.findById(scheduleId).orElse(null);
        if (s == null
                || !s.isEnabled()
                || s.getNextRunAt() == null
                || s.getNextRunAt().isAfter(now)) return false;
        Instant due = s.getNextRunAt();
        Migration m = migrations.findById(s.getMigrationId()).orElse(null);
        if (m == null) {
            schedules.delete(s);
            return false;
        }
        ScheduleRules.Rule rule = ScheduleService.rule(s, now);
        if (rule == null) {
            pause(s, m, due, "The schedule's rule is no longer valid (time zone " + s.getTimeZone() + ")");
            return true;
        }
        Instant next = rule.next(now);
        String dueText = due.atZone(rule.zone()).format(AT);
        if (m.getStatus().isActive()) {
            skip(
                    s,
                    m,
                    due,
                    next,
                    "Run " + m.getRun() + " was still going at " + dueText + ", so this time was skipped");
            return true;
        }
        if (compares.running(m.getId())) {
            skip(s, m, due, next, comparing(dueText));
            return true;
        }

        RunAsClient.Grant grant;
        try {
            grant = runAs.runAs(s.getOwner(), NEEDED, "schedule of migration " + m.getId() + " (" + m.getName() + ")");
        } catch (RunAsClient.OwnerProblem e) {
            pause(s, m, due, e.getMessage());
            return true;
        } catch (RunAsClient.Unavailable e) {
            waitFor(s, m, due, next, e.getMessage(), now);
            return true;
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        try {
            context.setAuthentication(authentication.convert(jwtDecoder.decode(grant.token())));
        } catch (JwtException e) {
            // Another secret than auth-service's (DATAMINE_JWT_SECRET differs): retried, then counted as not started.
            waitFor(s, m, due, next, "the token from auth-service was not accepted (" + e.getMessage() + ")", now);
            return true;
        }
        SecurityContextHolder.setContext(context);
        try {
            migrationService.startScheduled(m.getId());
            decide(s, due, ScheduleResult.STARTED, "Run " + (m.getRun() + 1) + " started as " + s.getOwner(), next);
        } catch (ApiException e) {
            int status = e.status().value();
            if (status == 503 || status == 401) {
                waitFor(s, m, due, next, e.getMessage(), now);
            } else if (status == 409
                    && migrations
                            .findById(m.getId())
                            .map(x -> x.getStatus().isActive())
                            .orElse(false)) {
                skip(s, m, due, next, "Another run began at " + dueText + ", so this time was skipped");
            } else if (status == 409 && compares.running(m.getId())) {
                skip(s, m, due, next, comparing(dueText));
            } else if (status == 403) {
                pause(s, m, due, e.getMessage());
            } else if (status == 404 && migrations.findById(m.getId()).isEmpty()) {
                return false; // deleted meanwhile, its schedule with it
            } else {
                notStarted(s, m, due, next, e.getMessage());
            }
        } catch (RuntimeException e) {
            notStarted(s, m, due, next, "The run could not start: " + ConnectionTester.describe(e));
        } finally {
            SecurityContextHolder.clearContext();
        }
        return true;
    }

    /** A data compare reads the target: a run would change it underneath, so the run waits for the next time. */
    private static String comparing(String dueText) {
        return "A data compare was running at " + dueText + ", so this time was skipped";
    }

    private void skip(MigrationSchedule s, Migration m, Instant due, Instant next, String message) {
        decide(s, due, ScheduleResult.SKIPPED, message, next);
        history.withoutRun(m.getId(), RunOutcome.SKIPPED, s.getOwner(), clock.instant(), message);
        logger.warn(m.getId(), null, "Schedule: " + message);
        audit.record(s.getOwner(), "SCHEDULE_SKIP", m.getName(), message, AuditOutcome.SUCCESS);
        notifier.scheduleEvent(EventType.SCHEDULE_SKIPPED, m, s.getOwner(), describe(s), due, message);
    }

    private void notStarted(MigrationSchedule s, Migration m, Instant due, Instant next, String reason) {
        if (s.getFailuresInRow() + 1 >= FAILURES_BEFORE_PAUSE) {
            pause(s, m, due, reason + " (" + FAILURES_BEFORE_PAUSE + " times in a row)");
            return;
        }
        String message = "The scheduled run did not start: " + reason;
        decide(s, due, ScheduleResult.NOT_STARTED, message, next);
        history.withoutRun(m.getId(), RunOutcome.NOT_STARTED, s.getOwner(), clock.instant(), message);
        logger.error(m.getId(), null, "Schedule: " + message);
        audit.record(s.getOwner(), "SCHEDULE_NOT_STARTED", m.getName(), message, AuditOutcome.FAILURE);
        notifier.scheduleEvent(EventType.SCHEDULE_NOT_STARTED, m, s.getOwner(), describe(s), due, message);
    }

    /** The owner can no longer run it, or it keeps failing: switched off until someone saves it again. */
    private void pause(MigrationSchedule s, Migration m, Instant due, String reason) {
        String message = reason + ". The schedule was switched off; saving it again makes you its owner and"
                + " switches it back on.";
        Instant now = clock.instant();
        boolean changed = update(s.getId(), due, fresh -> fresh.pause(message, now));
        if (!changed) return;
        history.withoutRun(m.getId(), RunOutcome.NOT_STARTED, s.getOwner(), now, message);
        logger.error(m.getId(), null, "Schedule: " + message);
        audit.record(s.getOwner(), "SCHEDULE_PAUSE", m.getName(), message, AuditOutcome.FAILURE);
        notifier.scheduleEvent(EventType.SCHEDULE_PAUSED, m, s.getOwner(), describe(s), due, message);
    }

    /** The rule as a sentence, for messages ("Every day at 02:00, Europe/Berlin time"). */
    private String describe(MigrationSchedule s) {
        try {
            ScheduleRules.Rule rule = ScheduleService.rule(s, clock.instant());
            if (rule != null) return rule.description();
        } catch (RuntimeException unreadable) {
            // an invalid rule is described by its stored form below
        }
        return (s.getCron() == null ? String.valueOf(s.getKind()) : s.getCron()) + ", " + s.getTimeZone() + " time";
    }

    /** Another service did not answer: the same due time is tried again until {@code schedule-retry} has passed. */
    private void waitFor(MigrationSchedule s, Migration m, Instant due, Instant next, String reason, Instant now) {
        Instant since = s.getRetryingSince() != null ? s.getRetryingSince() : now;
        if (Duration.between(since, now).compareTo(properties.scheduleRetry()) >= 0) {
            notStarted(
                    s,
                    m,
                    due,
                    next,
                    reason + " (waited " + properties.scheduleRetry().toMinutes() + " minutes)");
            return;
        }
        boolean first = s.getRetryingSince() == null;
        update(s.getId(), due, fresh -> fresh.retrying("Waiting to start: " + reason, now));
        if (first) {
            logger.warn(
                    m.getId(),
                    null,
                    "Schedule: the run waits, " + reason + "; it is tried again every "
                            + properties.schedulePoll().toSeconds() + " s");
        }
    }

    private void decide(MigrationSchedule s, Instant due, ScheduleResult result, String message, Instant next) {
        Instant now = clock.instant();
        update(s.getId(), due, fresh -> fresh.handled(result, message, now, next));
    }

    /**
     * Applies a change to the schedule as it is now, unless someone saved it meanwhile (its next run moved): their
     * new rule wins. Returns whether the change was applied.
     */
    private boolean update(Long id, Instant due, java.util.function.Consumer<MigrationSchedule> change) {
        try {
            Boolean applied = tx.execute(st -> {
                MigrationSchedule fresh = schedules.findById(id).orElse(null);
                if (fresh == null || !Objects.equals(fresh.getNextRunAt(), due)) return false;
                change.accept(fresh);
                schedules.saveAndFlush(fresh);
                return true;
            });
            return Boolean.TRUE.equals(applied);
        } catch (RuntimeException e) {
            log.warn("Schedule {} changed while its run was handled; the new rule applies: {}", id, e.toString());
            return false;
        }
    }
}
