package com.datamine.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The same {@code datamine.security.*} values the services use (the gateway does not depend on datamine-common). */
@ConfigurationProperties(prefix = "datamine.security")
public record JwtProperties(
        String jwtSecret, @DefaultValue("datamine") String issuer) {}
