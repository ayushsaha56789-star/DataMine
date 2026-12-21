package com.datamine.migration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/**
 * Settings of messages and webhooks ({@code datamine.notify.*}). Webhook addresses and signing secrets are stored
 * encrypted with the key in {@code datamine.encryption.*}, as connection-service's saved passwords are.
 *
 * @param publicUrl              the UI's address, for links in webhook messages ({@code DATAMINE_PUBLIC_URL})
 * @param webhookAllowedHosts    host names ({@code *.example.org} too), addresses or CIDR ranges webhooks may reach
 *                               although they are private or local ({@code DATAMINE_WEBHOOK_ALLOWED_HOSTS})
 * @param webhookPoll            how often due deliveries are sent; 0 switches sending off for this instance
 * @param webhookConnectTimeout  how long connecting to a receiver may take
 * @param webhookTimeout         how long a receiver may take to answer
 * @param webhookRetries         the waits between attempts; after the last one a delivery is given up
 * @param webhookFailuresBeforePause deliveries in a row that may fail before the webhook is switched off
 * @param keepNotifications      how long messages are kept
 * @param keepDeliveries         how long finished deliveries are kept in the log
 */
@ConfigurationProperties("datamine.notify")
public record NotifyProperties(
        @DefaultValue("http://localhost:4200") String publicUrl,
        @DefaultValue List<String> webhookAllowedHosts,
        @DefaultValue("3s") Duration webhookPoll,
        @DefaultValue("5s") Duration webhookConnectTimeout,
        @DefaultValue("10s") Duration webhookTimeout,
        @DefaultValue({"15s", "1m", "5m", "30m", "2h"}) List<Duration> webhookRetries,
        @DefaultValue("10") int webhookFailuresBeforePause,
        @DefaultValue("90d") Duration keepNotifications,
        @DefaultValue("30d") Duration keepDeliveries) {

    /** The UI's address without a trailing slash. */
    public String base() {
        String url = publicUrl == null || publicUrl.isBlank() ? "http://localhost:4200" : publicUrl.trim();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
