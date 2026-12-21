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
 * @param adminPassword   password of the {@code admin} user created on first start; the built-in default must be
 *                        changed at the first sign-in
 * @param signInFreeTries wrong passwords in a row for one user name from one address before sign-in waits; after
 *                        that the next attempt waits 1 second, then twice as long each time
 * @param signInWaitMax   the longest wait between attempts
 */
@ConfigurationProperties(prefix = "datamine.auth")
public record AuthProperties(
        @DefaultValue("15m") Duration tokenTtl,
        @DefaultValue("8h") Duration sessionIdle,
        @DefaultValue("24h") Duration sessionMax,
        @DefaultValue("30s") Duration refreshGrace,
        @DefaultValue("auto") CookieSecure cookieSecure,
        @DefaultValue(AuthProperties.DEFAULT_ADMIN_PASSWORD) String adminPassword,
        @DefaultValue("3") int signInFreeTries,
        @DefaultValue("15m") Duration signInWaitMax) {

    /** The first administrator's password when none is set: everyone knows it, so it must be changed. */
    public static final String DEFAULT_ADMIN_PASSWORD = "Admin@123";

    public AuthProperties {
        // an empty DATAMINE_ADMIN_PASSWORD is not set, as in .env and Compose: no administrator without a password
        if (adminPassword == null || adminPassword.isBlank()) adminPassword = DEFAULT_ADMIN_PASSWORD;
    }

    public enum CookieSecure {
        AUTO,
        ALWAYS,
        NEVER
    }
}
