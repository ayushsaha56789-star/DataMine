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
 * @param sql            the SQL workspace
 */
@ConfigurationProperties("datamine.connection")
public record ConnectionProperties(
        String encryptionKey,
        @DefaultValue("10s") Duration testTimeout,
        @DefaultValue("60s") Duration queryTimeout,
        @DefaultValue("500") int previewMaxRows,
        @DefaultValue Sql sql) {

    /**
     * Limits of the SQL workspace ({@code datamine.connection.sql.*}).
     *
     * @param timeout           how long one query may run
     * @param defaultRows       rows returned when a query does not ask for a number
     * @param maxRows           the most rows a query may ask for
     * @param maxLength         the longest query text, in characters
     * @param maxRunning        queries that may run at the same time in this service
     * @param maxRunningPerUser queries one person may run at the same time
     * @param historyKept       queries kept in each person's history
     * @param savedPerUser      saved queries one person may have
     */
    public record Sql(
            @DefaultValue("60s") Duration timeout,
            @DefaultValue("1000") int defaultRows,
            @DefaultValue("10000") int maxRows,
            @DefaultValue("100000") int maxLength,
            @DefaultValue("8") int maxRunning,
            @DefaultValue("2") int maxRunningPerUser,
            @DefaultValue("100") int historyKept,
            @DefaultValue("200") int savedPerUser) {

        public int timeoutSeconds() {
            return (int) Math.max(1, timeout.toSeconds());
        }
    }

    public int testTimeoutSeconds() {
        return (int) Math.max(1, testTimeout.toSeconds());
    }

    public int queryTimeoutSeconds() {
        return (int) Math.max(1, queryTimeout.toSeconds());
    }
}
