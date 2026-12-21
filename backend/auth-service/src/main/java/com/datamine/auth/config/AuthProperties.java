package com.datamine.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Sign-in settings ({@code datamine.auth.*}).
 *
 * @param tokenTtl        how long an access token is valid; the UI renews it before then
 * @param sessionIdle     a session that nothing renewed for this long ends (the UI renews while it is open)
 * @param sessionMax      the longest a session lasts, however often it is renewed
 * @param refreshGrace    how long the refresh token before the current one still renews (a reply that was lost, two
 *                        tabs at once); used later, it ends the session as a sign of theft
 * @param cookieSecure    when the refresh cookie gets {@code Secure}: {@code auto} over HTTPS only
 * @param adminPassword   password of the {@code admin} user created on first start
 * @param maxFailedLogins wrong passwords in a row before the account is locked
 * @param lockDuration    how long a locked account stays locked
 */
@ConfigurationProperties(prefix = "datamine.auth")
public record AuthProperties(
        @DefaultValue("15m") Duration tokenTtl,
        @DefaultValue("8h") Duration sessionIdle,
        @DefaultValue("24h") Duration sessionMax,
        @DefaultValue("30s") Duration refreshGrace,
        @DefaultValue("auto") CookieSecure cookieSecure,
        @DefaultValue("Admin@123") String adminPassword,
        @DefaultValue("5") int maxFailedLogins,
        @DefaultValue("15m") Duration lockDuration) {

    public enum CookieSecure {
        AUTO,
        ALWAYS,
        NEVER
    }
}
