package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;
import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.domain.EventType;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.domain.WebhookDelivery;
import com.datamine.migration.dto.NotifyDtos.DeliveryDto;
import com.datamine.migration.dto.NotifyDtos.EventTypeDto;
import com.datamine.migration.dto.NotifyDtos.TestResult;
import com.datamine.migration.dto.NotifyDtos.WebhookCreated;
import com.datamine.migration.dto.NotifyDtos.WebhookDto;
import com.datamine.migration.dto.NotifyDtos.WebhookRequest;
import com.datamine.migration.dto.NotifyDtos.WebhookSecret;
import com.datamine.migration.repository.WebhookDeliveryRepository;
import com.datamine.migration.repository.WebhookRepository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Webhooks, for whoever holds INTEGRATION_MANAGE. The address and the signing secret are stored encrypted; the
 * address is shown again only as a hint and the secret only when it is made. Every change is audited.
 */
@Service
public class WebhookService {

    static final int MAX_NAME = 100;
    static final int MAX_URL = 2000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final WebhookRepository webhooks;
    private final WebhookDeliveryRepository deliveries;
    private final UrlGuard guard;
    private final SecretCipher cipher;
    private final WebhookDispatcher dispatcher;
    private final Notifier notifier;
    private final AuditLogger audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final Clock clock;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public WebhookService(
            WebhookRepository webhooks,
            WebhookDeliveryRepository deliveries,
            UrlGuard webhookUrlGuard,
            SecretCipher webhookCipher,
            WebhookDispatcher dispatcher,
            Notifier notifier,
            AuditLogger audit,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.webhooks = webhooks;
        this.deliveries = deliveries;
        this.guard = webhookUrlGuard;
        this.cipher = webhookCipher;
        this.dispatcher = dispatcher;
        this.notifier = notifier;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
    }

    public List<EventTypeDto> events() {
        return EventType.subscribable().stream().map(EventTypeDto::of).toList();
    }

    public List<WebhookDto> list() {
        return readOnly.execute(s ->
                webhooks.findAllByOrderByNameAscIdAsc().stream().map(this::dto).toList());
    }

    public WebhookDto get(Long id) {
        return readOnly.execute(s -> dto(find(id)));
    }

    public WebhookCreated create(WebhookRequest request) {
        Valid v = validate(request, null);
        if (v.uri() == null) throw ApiException.invalid(Map.of("url", "Enter the address to send to"));
        String user = CurrentUser.username();
        String secret = newSecret();
        WebhookDto saved = tx.execute(s -> {
            if (webhooks.existsByNameIgnoreCase(v.name())) throw nameTaken();
            Instant now = clock.instant();
            Webhook w = new Webhook(UUID.randomUUID().toString(), user, now);
            w.configure(v.name(), request.kind(), v.events(), v.enabled(), user, now);
            w.setAddress(cipher.encrypt(v.url(), w.getUid() + ":url"), UrlGuard.hint(v.uri()));
            w.setSecret(cipher.encrypt(secret, w.getUid() + ":secret"));
            return dto(webhooks.save(w));
        });
        audit.success("WEBHOOK_CREATE", saved.name(), saved.kind() + " " + saved.urlHint() + ", " + saved.events());
        return new WebhookCreated(saved, secret);
    }

    /** Changes a webhook; a blank address keeps the saved one. Switching it on clears a pause. */
    public WebhookDto update(Long id, WebhookRequest request) {
        Valid v = validate(request, id);
        String user = CurrentUser.username();
        WebhookDto saved = tx.execute(s -> {
            Webhook w = find(id);
            if (webhooks.existsByNameIgnoreCaseAndIdNot(v.name(), id)) throw nameTaken();
            w.configure(v.name(), request.kind(), v.events(), v.enabled(), user, clock.instant());
            if (v.uri() != null) w.setAddress(cipher.encrypt(v.url(), w.getUid() + ":url"), UrlGuard.hint(v.uri()));
            return dto(webhooks.save(w));
        });
        audit.success(
                "WEBHOOK_UPDATE",
                saved.name(),
                (v.uri() != null ? "new address " + saved.urlHint() + ", " : "") + (saved.enabled() ? "on" : "off")
                        + ", " + saved.events());
        return saved;
    }

    public void delete(Long id) {
        String name = tx.execute(s -> {
            Webhook w = find(id);
            deliveries.deleteByWebhook(id);
            webhooks.delete(w);
            return w.getName();
        });
        audit.success("WEBHOOK_DELETE", name, null);
    }

    /** A new signing secret; the old one stops working at once. */
    public WebhookSecret regenerateSecret(Long id) {
        String secret = newSecret();
        String name = tx.execute(s -> {
            Webhook w = find(id);
            w.setSecret(cipher.encrypt(secret, w.getUid() + ":secret"));
            webhooks.save(w);
            return w.getName();
        });
        audit.success("WEBHOOK_SECRET", name, "New signing secret");
        return new WebhookSecret(secret);
    }

    /** Sends a test message now and waits for the answer; works for a switched-off webhook too. */
    public TestResult test(Long id) {
        String user = CurrentUser.username();
        Long deliveryId = tx.execute(s -> {
            Webhook w = find(id);
            String json = notifier.testEvent(w, user);
            WebhookDelivery d =
                    new WebhookDelivery(w.getId(), eventId(json), EventType.WEBHOOK_TEST, json, clock.instant());
            d.hold(); // sent below, not by the dispatcher
            return deliveries.save(d).getId();
        });
        WebhookDelivery d = dispatcher.attempt(deliveryId, false);
        boolean ok = d.getStatus() == DeliveryStatus.DELIVERED;
        String name = readOnly.execute(s -> find(id).getName());
        if (ok) audit.success("WEBHOOK_TEST", name, "HTTP " + d.getResponseStatus());
        else audit.failure("WEBHOOK_TEST", name, d.getError());
        return new TestResult(ok, d.getResponseStatus(), d.getError(), d.getDurationMs(), delivery(d));
    }

    /** The delivery log, newest first; {@code status} keeps one status. */
    public PageResponse<DeliveryDto> deliveries(Long id, DeliveryStatus status, Integer page, Integer size) {
        return readOnly.execute(s -> {
            find(id);
            Pageable p = PageResponse.request(page, size, Sort.unsorted());
            Page<WebhookDelivery> found = status == null
                    ? deliveries.findByWebhookIdOrderByIdDesc(id, p)
                    : deliveries.findByWebhookIdAndStatusOrderByIdDesc(id, status, p);
            return PageResponse.of(found, this::delivery);
        });
    }

    /**
     * Sends a finished delivery's event again, as a new delivery with the same event id (so a receiver that keeps
     * event ids can tell it saw it before). The dispatcher sends it within seconds.
     */
    public DeliveryDto resend(Long id, Long deliveryId) {
        DeliveryDto copy = tx.execute(s -> {
            Webhook w = find(id);
            if (!w.isEnabled()) throw ApiException.conflict("Switch the webhook on first: it is off");
            WebhookDelivery d = deliveries
                    .findByIdAndWebhookId(deliveryId, id)
                    .orElseThrow(() -> ApiException.notFound("Delivery", deliveryId));
            if (!d.isFinished()) throw ApiException.conflict("This delivery is still being sent");
            if (d.getEventType() == EventType.WEBHOOK_TEST) {
                throw ApiException.conflict("Use the test button to send a new test message");
            }
            return delivery(deliveries.save(
                    new WebhookDelivery(id, d.getEventId(), d.getEventType(), d.getPayload(), clock.instant())));
        });
        audit.success("WEBHOOK_RESEND", copy.title(), "Delivery " + deliveryId + " sent again");
        return copy;
    }

    // ------------------------------------------------------------------ helpers

    private record Valid(String name, String url, URI uri, Set<EventType> events, boolean enabled) {}

    private Valid validate(WebhookRequest r, Long id) {
        if (r == null) throw ApiException.badRequest("The webhook is missing");
        Map<String, String> errors = new LinkedHashMap<>();
        String name = r.name() == null ? "" : r.name().strip();
        if (name.isEmpty()) errors.put("name", "Enter a name");
        else if (name.length() > MAX_NAME) errors.put("name", "Use at most " + MAX_NAME + " characters");
        if (r.kind() == null) errors.put("kind", "Choose Slack, Microsoft Teams or JSON");
        String url = r.url() == null ? "" : r.url().strip();
        URI uri = null;
        if (url.isEmpty()) {
            if (id == null) errors.put("url", "Enter the address to send to");
        } else if (url.length() > MAX_URL) {
            errors.put("url", "Use at most " + MAX_URL + " characters");
        } else {
            try {
                uri = guard.check(url);
            } catch (UrlGuard.Refused e) {
                errors.put("url", e.getMessage());
            }
        }
        Set<EventType> events = new LinkedHashSet<>();
        if (r.events() != null) {
            for (EventType t : r.events()) {
                if (t == null) continue;
                if (!EventType.subscribable().contains(t)) errors.put("events", t + " cannot be chosen");
                else events.add(t);
            }
        }
        if (events.isEmpty() && !errors.containsKey("events")) errors.put("events", "Choose at least one event");
        if (!errors.isEmpty()) throw ApiException.invalid(errors);
        return new Valid(name, url, uri, events, r.enabled() == null || r.enabled());
    }

    private Webhook find(Long id) {
        return webhooks.findById(id).orElseThrow(() -> ApiException.notFound("Webhook", id));
    }

    private static ApiException nameTaken() {
        return ApiException.invalid(Map.of("name", "Another webhook has this name"));
    }

    /** 32 random bytes, URL-safe base64, with a prefix that says what it is. */
    static String newSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String eventId(String json) {
        return mapper.readTree(json).get("id").asString();
    }

    private WebhookDto dto(Webhook w) {
        return new WebhookDto(
                w.getId(),
                w.getName(),
                w.getKind(),
                w.getUrlHint(),
                List.copyOf(w.eventTypes()),
                w.isEnabled(),
                w.getPausedReason(),
                w.getFailuresInRow(),
                w.getLastDeliveryAt(),
                w.getLastDeliveryStatus(),
                w.getId() == null
                        ? 0
                        : deliveries.countByWebhookIdAndStatus(w.getId(), DeliveryStatus.PENDING)
                                + deliveries.countByWebhookIdAndStatus(w.getId(), DeliveryStatus.RETRYING),
                w.getCreatedBy(),
                w.getCreatedAt(),
                w.getUpdatedBy(),
                w.getUpdatedAt());
    }

    private DeliveryDto delivery(WebhookDelivery d) {
        String title = null;
        try {
            JsonNode node = mapper.readTree(d.getPayload()).get("title");
            if (node != null && !node.isNull()) title = node.asString();
        } catch (RuntimeException unreadable) {
            // the log still shows the event type
        }
        return new DeliveryDto(
                d.getId(),
                d.getWebhookId(),
                d.getEventId(),
                d.getEventType(),
                d.getEventType().code(),
                title,
                d.getStatus(),
                d.getAttempts(),
                d.getCreatedAt(),
                d.getNextAttemptAt(),
                d.getLastAttemptAt(),
                d.getDeliveredAt(),
                d.getResponseStatus(),
                d.getError(),
                d.getDurationMs(),
                d.getPayload());
    }
}
