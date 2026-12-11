package com.datamine.connection.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings of the connection service ({@code datamine.connection.*}).
 *
 * @param encryptionKey  key for stored passwords: a base64 32-byte key ({@code openssl rand -base64 32}) or a
 *                       passphrase of at least 16 characters. Changing it makes saved passwords unreadable.
 * @param testTimeout    how long a connection test (and opening an explorer connection) may take
 * @param queryTimeout   limit for preview and row-count queries on the user's database
 * @param previewMaxRows the largest preview a caller may ask for
 */
@ConfigurationProperties("datamine.connection")
public record ConnectionProperties(
        String encryptionKey,
        @DefaultValue("10s") Duration testTimeout,
        @DefaultValue("60s") Duration queryTimeout,
        @DefaultValue("500") int previewMaxRows) {

    public int testTimeoutSeconds() {
        return (int) Math.max(1, testTimeout.toSeconds());
    }

    public int queryTimeoutSeconds() {
        return (int) Math.max(1, queryTimeout.toSeconds());
    }
}
