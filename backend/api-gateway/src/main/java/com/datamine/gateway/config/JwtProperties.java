package com.datamine.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The same {@code datamine.security.*} values the services use (the gateway does not depend on datamine-common).
 *
 * @param jwtSecret   checks the signature of sign-in tokens
 * @param issuer      the issuer sign-in tokens must name
 * @param internalKey sent to auth-service when the gateway asks about a session
 */
@ConfigurationProperties(prefix = "datamine.security")
public record JwtProperties(
        String jwtSecret, @DefaultValue("datamine") String issuer, String internalKey) {}
