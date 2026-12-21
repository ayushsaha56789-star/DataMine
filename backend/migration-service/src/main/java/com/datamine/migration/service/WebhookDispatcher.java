package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.crypto.SecretCipher;
import com.datamine.migration.config.MigrationMetrics;
import com.datamine.migration.config.NotifyProperties;
import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.domain.WebhookDelivery;
import com.datamine.migration.repository.NotificationRepository;
import com.datamine.migration.repository.WebhookDeliveryRepository;
import com.datamine.migration.repository.WebhookRepository;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Sends webhook deliveries, every {@code datamine.notify.webhook-poll} (3 s), one after another on its own thread.
 * Each attempt checks the address again ({@link UrlGuard}), makes the body for the webhook's kind, signs it and
 * posts it. A network error, a 5xx, 408 or 429 is tried again after the waits of {@code webhook-retries} (or the
 * receiver's longer Retry-After); other answers are final. After {@code webhook-failures-before-pause} deliveries
 * in a row fail, the webhook is switched off and whoever last saved it gets a message. Old messages and finished
 * deliveries are removed once an hour.
 */
@Component
public class WebhookDispatcher implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    static final List<DeliveryStatus> OPEN = List.of(DeliveryStatus.PENDING, DeliveryStatus.RETRYING);
    static final List<DeliveryStatus> FINISHED = List.of(DeliveryStatus.DELIVERED, DeliveryStatus.FAILED);
    static final int BATCH = 20;
    static final String SYSTEM = "datamine";

    private final WebhookDeliveryRepository deliveries;
    private final WebhookRepository webhooks;
    private final NotificationRepository notifications;
    private final WebhookPayloads payloads;
    private final WebhookSender sender;
    private final UrlGuard guard;
    private final SecretCipher cipher;
    private final Notifier notifier;
    private final AuditLogger audit;
    private final NotifyProperties properties;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final MeterRegistry meters;

    private ScheduledExecutorService executor;
    private volatile boolean running;
    private Instant lastCleanup = Instant.EPOCH;

    public WebhookDispatcher(
            WebhookDeliveryRepository deliveries,
            WebhookRepository webhooks,
            NotificationRepository notifications,
            WebhookPayloads payloads,
            WebhookSender sender,
            UrlGuard webhookUrlGuard,
            SecretCipher webhookCipher,
            Notifier notifier,
            AuditLogger audit,
            NotifyProperties properties,
            PlatformTransactionManager transactionManager,
            Clock clock,
            MeterRegistry meters) {
        this.deliveries = deliveries;
        this.webhooks = webhooks;
        this.notifications = notifications;
        this.payloads = payloads;
        this.sender = sender;
        this.guard = webhookUrlGuard;
        this.cipher = webhookCipher;
        this.notifier = notifier;
        this.audit = audit;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.meters = meters;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void start() {
        Duration poll = properties.webhookPoll();
        running = true;
        if (poll == null || poll.isZero() || poll.isNegative()) {
            log.info("Webhooks are not sent by this instance (datamine.notify.webhook-poll is 0)");
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "webhooks");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::check, poll.toMillis(), poll.toMillis(), TimeUnit.MILLISECONDS);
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

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 1000;
    }

    private void check() {
        try {
            tick();
        } catch (Throwable e) {
            log.warn("Sending webhooks failed: {}", e.toString());
        }
    }

    /** Sends every due delivery (up to a batch) and tidies up once an hour; returns how many were tried. */
    public int tick() {
        Instant now = clock.instant();
        List<Long> due = deliveries.due(OPEN, now, PageRequest.of(0, BATCH));
        int tried = 0;
        for (Long id : due) {
            try {
                attempt(id, true);
                tried++;
            } catch (RuntimeException e) {
                log.warn("Webhook delivery {} could not be sent: {}", id, e.toString());
            }
        }
        if (Duration.between(lastCleanup, now).toHours() >= 1) {
            lastCleanup = now;
            cleanup(now);
        }
        return tried;
    }

    /**
     * One attempt of a delivery. With {@code mayRetry} false (the test button) the first answer is final and the
     * webhook's counters are left alone. Returns the delivery as it is afterwards.
     */
    public WebhookDelivery attempt(Long deliveryId, boolean mayRetry) {
        record Work(WebhookDelivery delivery, Webhook webhook) {}
        Work work = tx.execute(s -> {
            WebhookDelivery d = deliveries.findById(deliveryId).orElse(null);
            Webhook w = d == null ? null : webhooks.findById(d.getWebhookId()).orElse(null);
            return new Work(d, w);
        });
        WebhookDelivery d = work.delivery();
        if (d == null || d.isFinished()) return d;
        Webhook w = work.webhook();
        if (w == null) return abandon(deliveryId, "The webhook was removed");
        if (mayRetry && !w.isEnabled()) return abandon(deliveryId, "The webhook is switched off");

        WebhookSender.Result result;
        try {
            URI uri = guard.check(cipher.decrypt(w.getUrl(), w.getUid() + ":url"));
            String secret = cipher.decrypt(w.getSecret(), w.getUid() + ":secret");
            String body = payloads.body(w.getKind(), d.getPayload());
            long timestamp = clock.instant().getEpochSecond();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-DataMine-Event", d.getEventType().code());
            headers.put("X-DataMine-Event-Id", d.getEventId());
            headers.put("X-DataMine-Delivery", String.valueOf(d.getId()));
            headers.put("X-DataMine-Timestamp", String.valueOf(timestamp));
            headers.put("X-DataMine-Signature", WebhookPayloads.signature(secret, timestamp, body));
            result = sender.post(uri, body, headers);
        } catch (UrlGuard.Refused e) {
            result = new WebhookSender.Result(false, null, e.getMessage(), 0, e.isTemporary(), null);
        } catch (SecretCipher.UnreadableSecretException e) {
            result = new WebhookSender.Result(
                    false,
                    null,
                    "The webhook's address or secret cannot be read: it was saved with an encryption key this"
                            + " installation does not have. Edit the webhook, enter its address again and make a new"
                            + " secret",
                    0,
                    false,
                    null);
        } catch (RuntimeException e) {
            log.warn("Webhook delivery {} could not be prepared", deliveryId, e);
            result = new WebhookSender.Result(false, null, "DataMine could not send it: " + e, 0, false, null);
        }
        return record(deliveryId, result, mayRetry);
    }

    /** Records an attempt's result; a finished delivery updates the webhook's counters (not for tests). */
    private WebhookDelivery record(Long deliveryId, WebhookSender.Result r, boolean mayRetry) {
        Instant at = clock.instant();
        WebhookDelivery done = tx.execute(s -> {
            WebhookDelivery d = deliveries.findById(deliveryId).orElseThrow();
            d.attempted(at, r.tookMs(), r.status(), r.error(), r.ok(), r.ok() ? null : retryAt(d, r, at, mayRetry));
            return deliveries.save(d);
        });
        if (mayRetry && done.getEventType() != EventType.WEBHOOK_TEST) {
            // for Prometheus: each attempt, as the delivery stands after it (delivered, retrying or failed)
            MigrationMetrics.webhookAttempts(meters, done.getStatus()).increment();
        }
        if (mayRetry && done.isFinished() && done.getEventType() != EventType.WEBHOOK_TEST) {
            counted(done, at);
        }
        return done;
    }

    private Instant retryAt(WebhookDelivery d, WebhookSender.Result r, Instant at, boolean mayRetry) {
        List<Duration> waits = properties.webhookRetries();
        int attempt = d.getAttempts() + 1; // the attempt being recorded
        if (!mayRetry || !r.retryable() || waits == null || attempt > waits.size()) return null;
        Duration wait = waits.get(attempt - 1);
        Duration longest = waits.getLast();
        if (r.retryAfter() != null && r.retryAfter().compareTo(wait) > 0) {
            wait = r.retryAfter().compareTo(longest) > 0 ? longest : r.retryAfter();
        }
        return at.plus(wait);
    }

    /** The webhook's last delivery and its failures in a row; may switch it off (in its own transaction). */
    private void counted(WebhookDelivery d, Instant at) {
        try {
            Webhook paused = tx.execute(s -> {
                Webhook w = webhooks.findById(d.getWebhookId()).orElse(null);
                if (w == null) return null;
                boolean off = w.delivered(d.getStatus(), at, properties.webhookFailuresBeforePause(), d.getError());
                webhooks.save(w);
                return off ? w : null;
            });
            if (paused != null) {
                log.warn("Webhook {} switched off: {}", paused.getName(), paused.getPausedReason());
                audit.record(SYSTEM, "WEBHOOK_PAUSE", paused.getName(), paused.getPausedReason(), AuditOutcome.FAILURE);
                notifier.webhookPaused(paused);
            }
        } catch (RuntimeException e) {
            log.warn("Webhook {} not updated after delivery {}: {}", d.getWebhookId(), d.getId(), e.toString());
        }
    }

    private WebhookDelivery abandon(Long deliveryId, String reason) {
        Instant at = clock.instant();
        return tx.execute(s -> {
            WebhookDelivery d = deliveries.findById(deliveryId).orElseThrow();
            d.abandon(reason, at);
            return deliveries.save(d);
        });
    }

    private void cleanup(Instant now) {
        try {
            int messages = notifications.deleteOlderThan(now.minus(properties.keepNotifications()));
            int sent = deliveries.deleteOlderThan(now.minus(properties.keepDeliveries()), FINISHED);
            if (messages + sent > 0)
                log.info("Removed {} old message(s) and {} old webhook deliveries", messages, sent);
        } catch (RuntimeException e) {
            log.warn("Old messages and deliveries not removed: {}", e.toString());
        }
    }
}
