package com.datamine.migration.service;

import com.datamine.migration.config.NotifyProperties;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationRun;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.Notification;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.domain.WebhookDelivery;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.MigrationRunRepository;
import com.datamine.migration.repository.NotificationRepository;
import com.datamine.migration.repository.WatchRepository;
import com.datamine.migration.repository.WebhookDeliveryRepository;
import com.datamine.migration.repository.WebhookRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Turns what happened into messages and webhook deliveries. A run's end reaches whoever started it (a schedule's
 * run, its owner) and everyone watching the migration; a schedule's trouble reaches its owner and the watchers.
 * Every enabled webhook that subscribes to the event gets a delivery, sent by {@link WebhookDispatcher}. Like the
 * run history, this is a record, not a control: a failure here is logged and never fails a run.
 */
@Component
public class Notifier {

    private static final Logger log = LoggerFactory.getLogger(Notifier.class);

    private final MigrationRepository migrations;
    private final MigrationRunRepository runs;
    private final WatchRepository watches;
    private final NotificationRepository notifications;
    private final WebhookRepository webhooks;
    private final WebhookDeliveryRepository deliveries;
    private final WebhookPayloads payloads;
    private final NotifyProperties properties;
    private final TransactionTemplate tx;
    private final Clock clock;

    public Notifier(
            MigrationRepository migrations,
            MigrationRunRepository runs,
            WatchRepository watches,
            NotificationRepository notifications,
            WebhookRepository webhooks,
            WebhookDeliveryRepository deliveries,
            WebhookPayloads payloads,
            NotifyProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.migrations = migrations;
        this.runs = runs;
        this.watches = watches;
        this.notifications = notifications;
        this.webhooks = webhooks;
        this.deliveries = deliveries;
        this.payloads = payloads;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** A run ended with the migration's final status. */
    public void runEnded(Long migrationId, int run, MigrationStatus status) {
        EventType type = switch (status) {
            case COMPLETED -> EventType.RUN_COMPLETED;
            case COMPLETED_WITH_WARNINGS -> EventType.RUN_COMPLETED_WITH_WARNINGS;
            case FAILED -> EventType.RUN_FAILED;
            case STOPPED -> EventType.RUN_STOPPED;
            default -> null;
        };
        if (type == null) return;
        try {
            tx.executeWithoutResult(s -> {
                Migration m = migrations.findById(migrationId).orElse(null);
                if (m == null) return;
                MigrationRun line = runs.findFirstByMigrationIdAndRunOrderByIdDesc(migrationId, run)
                        .orElse(null);
                Set<String> to = new LinkedHashSet<>();
                String starter = line != null && line.getStartedBy() != null ? line.getStartedBy() : m.getStartedBy();
                if (starter != null) to.add(starter);
                to.addAll(watches.usernames(migrationId));
                if (type == EventType.RUN_STOPPED && line != null && line.getStoppedBy() != null) {
                    to.remove(line.getStoppedBy());
                }
                NotifyEvent event = new NotifyEvent(
                        UUID.randomUUID().toString(),
                        type,
                        clock.instant(),
                        runTitle(type, m.getName()),
                        runMessage(type, run, line),
                        "/migrations/" + m.getId(),
                        facts(m),
                        line == null ? null : facts(line, status),
                        null);
                publish(event, to, m.getId(), run);
            });
        } catch (RuntimeException e) {
            log.warn("Messages for migration {} run {} not sent: {}", migrationId, run, e.toString());
        }
    }

    /** A schedule came due without a run, or was switched off. */
    public void scheduleEvent(
            EventType type, Migration m, String owner, String description, Instant due, String message) {
        try {
            tx.executeWithoutResult(s -> {
                Set<String> to = new LinkedHashSet<>();
                if (owner != null) to.add(owner);
                to.addAll(watches.usernames(m.getId()));
                String title = switch (type) {
                    case SCHEDULE_SKIPPED -> m.getName() + ": scheduled run skipped";
                    case SCHEDULE_NOT_STARTED -> m.getName() + ": scheduled run did not start";
                    case SCHEDULE_PAUSED -> m.getName() + ": schedule switched off";
                    default -> m.getName();
                };
                NotifyEvent event = new NotifyEvent(
                        UUID.randomUUID().toString(),
                        type,
                        clock.instant(),
                        title,
                        message,
                        "/migrations/" + m.getId(),
                        facts(m),
                        null,
                        new NotifyEvent.ScheduleFacts(description, owner, due));
                publish(event, to, m.getId(), null);
            });
        } catch (RuntimeException e) {
            log.warn("Messages for the schedule of migration {} not sent: {}", m.getId(), e.toString());
        }
    }

    /** DataMine switched a webhook off: whoever last saved it gets a message (never a webhook). */
    public void webhookPaused(Webhook w) {
        try {
            String to = w.getUpdatedBy() != null ? w.getUpdatedBy() : w.getCreatedBy();
            tx.executeWithoutResult(s -> notifications.save(new Notification(
                    to,
                    EventType.WEBHOOK_PAUSED,
                    "Webhook " + w.getName() + " switched off",
                    w.getPausedReason(),
                    null,
                    null,
                    clock.instant())));
        } catch (RuntimeException e) {
            log.warn("Message about webhook {} not saved: {}", w.getId(), e.toString());
        }
    }

    /** The event a webhook's test button sends (DataMine's JSON). */
    public String testEvent(Webhook w, String user) {
        NotifyEvent event = new NotifyEvent(
                UUID.randomUUID().toString(),
                EventType.WEBHOOK_TEST,
                clock.instant(),
                "Test message from DataMine",
                "Sent by " + user + " with the test button of the webhook \"" + w.getName()
                        + "\". If you can read this, the webhook works.",
                "/admin/integrations",
                null,
                null,
                null);
        return payloads.event(event, properties.base());
    }

    private void publish(NotifyEvent event, Collection<String> recipients, Long migrationId, Integer run) {
        List<Notification> messages = new ArrayList<>();
        for (String recipient : recipients) {
            messages.add(new Notification(
                    recipient, event.type(), event.title(), event.message(), migrationId, run, event.at()));
        }
        notifications.saveAll(messages);
        String json = null;
        for (Webhook w : webhooks.findByEnabledTrue()) {
            if (!w.subscribes(event.type())) continue;
            if (json == null) json = payloads.event(event, properties.base());
            deliveries.save(new WebhookDelivery(w.getId(), event.id(), event.type(), json, event.at()));
        }
    }

    private static NotifyEvent.MigrationFacts facts(Migration m) {
        return new NotifyEvent.MigrationFacts(
                m.getId(),
                m.getName(),
                m.getSourceConnectionName() + " · " + m.getSourceSchema(),
                m.getTargetConnectionName() + " · " + m.getTargetSchema());
    }

    private static NotifyEvent.RunFacts facts(MigrationRun r, MigrationStatus status) {
        return new NotifyEvent.RunFacts(
                r.getRun() == null ? 0 : r.getRun(),
                r.getTrigger() == null ? RunTrigger.MANUAL : r.getTrigger(),
                r.getStartedBy(),
                status.name(),
                r.getStartedAt(),
                r.getEndedAt(),
                r.getActiveMs(),
                r.getRowsRead(),
                r.getRowsWritten(),
                Math.max(0, r.getRowsWritten() - r.getRowsUpdated()),
                r.getRowsUpdated(),
                r.getRowsSkipped(),
                r.getTableCount(),
                r.getTablesCompleted(),
                r.getWarnings());
    }

    static String runTitle(EventType type, String name) {
        return switch (type) {
            case RUN_COMPLETED -> name + " completed";
            case RUN_COMPLETED_WITH_WARNINGS -> name + " completed with warnings";
            case RUN_FAILED -> name + " failed";
            case RUN_STOPPED -> name + " was stopped";
            default -> name;
        };
    }

    static String runMessage(EventType type, int run, MigrationRun line) {
        if (line == null) return "Run " + run;
        String rows = WebhookPayloads.grouped(line.getRowsWritten()) + " rows";
        String took = line.getActiveMs() > 0 ? " in " + WebhookPayloads.took(line.getActiveMs()) : "";
        return switch (type) {
            case RUN_COMPLETED -> "Run " + run + " wrote " + rows + took + ".";
            case RUN_COMPLETED_WITH_WARNINGS -> {
                List<String> parts = new ArrayList<>();
                if (line.getRowsSkipped() > 0) {
                    parts.add(WebhookPayloads.grouped(line.getRowsSkipped()) + " rows skipped");
                }
                if (line.getWarnings() > 0) parts.add(line.getWarnings() + " warning(s) at the end");
                yield "Run " + run + " wrote " + rows + took + (parts.isEmpty() ? "" : "; " + String.join(", ", parts))
                        + ". The log has the details.";
            }
            case RUN_FAILED ->
                "Run " + run + ": " + (line.getMessage() == null ? "it did not finish" : line.getMessage());
            case RUN_STOPPED ->
                "Run " + run + " was stopped"
                        + (line.getStoppedBy() == null ? "" : " by " + line.getStoppedBy()) + " after "
                        + line.getTablesCompleted() + " of " + line.getTableCount() + " tables; " + rows
                        + " are on the target.";
            default -> "Run " + run;
        };
    }
}
