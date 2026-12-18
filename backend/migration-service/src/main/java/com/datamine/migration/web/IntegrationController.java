package com.datamine.migration.web;

import com.datamine.common.web.PageResponse;
import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.dto.NotifyDtos.DeliveryDto;
import com.datamine.migration.dto.NotifyDtos.EventTypeDto;
import com.datamine.migration.dto.NotifyDtos.TestResult;
import com.datamine.migration.dto.NotifyDtos.WebhookCreated;
import com.datamine.migration.dto.NotifyDtos.WebhookDto;
import com.datamine.migration.dto.NotifyDtos.WebhookRequest;
import com.datamine.migration.dto.NotifyDtos.WebhookSecret;
import com.datamine.migration.service.WebhookService;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Webhooks to Slack, Microsoft Teams or any address that takes JSON. Everything here needs INTEGRATION_MANAGE. */
@RestController
@RequestMapping("/api/integrations")
@PreAuthorize("hasAuthority('INTEGRATION_MANAGE')")
public class IntegrationController {

    private final WebhookService webhooks;

    public IntegrationController(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    /** The events a webhook can subscribe to. */
    @GetMapping("/events")
    public List<EventTypeDto> events() {
        return webhooks.events();
    }

    @GetMapping("/webhooks")
    public List<WebhookDto> list() {
        return webhooks.list();
    }

    /** Adds a webhook; the answer holds its signing secret, which is never shown again. */
    @PostMapping("/webhooks")
    @ResponseStatus(HttpStatus.CREATED)
    public WebhookCreated create(@RequestBody WebhookRequest request) {
        return webhooks.create(request);
    }

    @GetMapping("/webhooks/{id}")
    public WebhookDto get(@PathVariable Long id) {
        return webhooks.get(id);
    }

    /** Changes a webhook; a blank address keeps the saved one. */
    @PutMapping("/webhooks/{id}")
    public WebhookDto update(@PathVariable Long id, @RequestBody WebhookRequest request) {
        return webhooks.update(id, request);
    }

    /** Removes a webhook and its delivery log. */
    @DeleteMapping("/webhooks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        webhooks.delete(id);
    }

    /** Sends a test message now and returns the receiver's answer. */
    @PostMapping("/webhooks/{id}/test")
    public TestResult test(@PathVariable Long id) {
        return webhooks.test(id);
    }

    /** A new signing secret, shown once; the old one stops working at once. */
    @PostMapping("/webhooks/{id}/secret")
    public WebhookSecret regenerateSecret(@PathVariable Long id) {
        return webhooks.regenerateSecret(id);
    }

    @GetMapping("/webhooks/{id}/deliveries")
    public PageResponse<DeliveryDto> deliveries(
            @PathVariable Long id,
            @RequestParam(required = false) DeliveryStatus status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return webhooks.deliveries(id, status, page, size);
    }

    /** Sends a finished delivery's event again (a new delivery with the same event id). */
    @PostMapping("/webhooks/{id}/deliveries/{deliveryId}/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DeliveryDto resend(@PathVariable Long id, @PathVariable Long deliveryId) {
        return webhooks.resend(id, deliveryId);
    }
}
