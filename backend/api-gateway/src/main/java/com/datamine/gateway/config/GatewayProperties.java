package com.datamine.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * Gateway settings ({@code datamine.gateway.*}) plus the shared JWT settings ({@code datamine.security.*}).
 *
 * @param corsAllowedOrigins browser origins allowed to call the API (the Angular app)
 * @param services           services listed by {@code /api/system/health}, in display order
 */
@ConfigurationProperties(prefix = "datamine.gateway")
public record GatewayProperties(
        @DefaultValue({"http://localhost:4200", "http://127.0.0.1:4200"})
        List<String> corsAllowedOrigins,

        @DefaultValue({
            "discovery-server",
            "api-gateway",
            "auth-service",
            "connection-service",
            "schema-service",
            "migration-service"
        })
        List<String> services) {}
