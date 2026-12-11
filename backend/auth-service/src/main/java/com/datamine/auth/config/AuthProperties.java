package com.datamine.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Sign-in settings ({@code datamine.auth.*}).
 *
 * @param tokenTtl        how long an access token is valid
 * @param adminPassword   password of the {@code admin} user created on first start
 * @param maxFailedLogins wrong passwords in a row before the account is locked
 * @param lockDuration    how long a locked account stays locked
 */
@ConfigurationProperties(prefix = "datamine.auth")
public record AuthProperties(
        @DefaultValue("8h") Duration tokenTtl,
        @DefaultValue("Admin@123") String adminPassword,
        @DefaultValue("5") int maxFailedLogins,
        @DefaultValue("15m") Duration lockDuration) {}
