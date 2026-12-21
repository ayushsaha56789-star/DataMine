package com.datamine.migration.config;

import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.repository.MigrationRepository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Migrations by status for Prometheus ({@code datamine_migrations{status="failed"}}): counted in the database when
 * Prometheus asks, at most every {@value #FRESH_SECONDS} seconds, so several gauges read one count. And the ended runs
 * ({@code datamine_migration_runs_total}), there from the start at 0: a counter that first appears at 1 has no
 * increase for Prometheus, and the first failed run would not raise the alert. The attempts to deliver webhook
 * messages ({@code datamine_webhook_attempts_total}) likewise.
 */
@Component
public class MigrationMetrics implements MeterBinder {

    /** The statuses a run ends in. */
    private static final List<MigrationStatus> ENDINGS = List.of(
            MigrationStatus.COMPLETED,
            MigrationStatus.COMPLETED_WITH_WARNINGS,
            MigrationStatus.STOPPED,
            MigrationStatus.FAILED);

    private static final Logger log = LoggerFactory.getLogger(MigrationMetrics.class);
    private static final long FRESH_SECONDS = 10;

    private final MigrationRepository migrations;
    private final Clock clock;
    private Map<MigrationStatus, Long> counts = new EnumMap<>(MigrationStatus.class);
    private Instant counted = Instant.EPOCH;

    MigrationMetrics(MigrationRepository migrations, Clock clock) {
        this.migrations = migrations;
        this.clock = clock;
    }

    /** The count of runs that ended in this status, started this way (each attempt). */
    public static Counter runs(MeterRegistry registry, MigrationStatus outcome, RunTrigger trigger) {
        return Counter.builder("datamine.migration.runs")
                .description("Migration runs that ended (each attempt), by outcome and by what started them")
                .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .tag("trigger", trigger.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    /** The count of attempts to deliver a webhook message that left it in this status. */
    public static Counter webhookAttempts(MeterRegistry registry, DeliveryStatus outcome) {
        return Counter.builder("datamine.webhook.attempts")
                .description("Attempts to deliver webhook messages, by what they led to")
                .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (MigrationStatus outcome : ENDINGS) {
            for (RunTrigger trigger : RunTrigger.values()) runs(registry, outcome, trigger);
        }
        for (DeliveryStatus outcome :
                List.of(DeliveryStatus.DELIVERED, DeliveryStatus.RETRYING, DeliveryStatus.FAILED)) {
            webhookAttempts(registry, outcome);
        }
        for (MigrationStatus status : MigrationStatus.values()) {
            Gauge.builder("datamine.migrations", this, m -> m.count(status))
                    .description("Migrations in each status")
                    .tag("status", status.name().toLowerCase(Locale.ROOT))
                    .register(registry);
        }
    }

    private synchronized double count(MigrationStatus status) {
        Instant now = clock.instant();
        if (Duration.between(counted, now).getSeconds() >= FRESH_SECONDS) {
            try {
                Map<MigrationStatus, Long> fresh = new EnumMap<>(MigrationStatus.class);
                for (Object[] row : migrations.countByStatus()) {
                    fresh.put((MigrationStatus) row[0], ((Number) row[1]).longValue());
                }
                counts = fresh;
            } catch (RuntimeException e) {
                log.debug("Could not count the migrations by status: {}", e.getMessage());
            }
            counted = now;
        }
        return counts.getOrDefault(status, 0L);
    }
}
