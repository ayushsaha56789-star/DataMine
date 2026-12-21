package com.datamine.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/**
 * Gateway settings ({@code datamine.gateway.*}) plus the shared JWT settings ({@code datamine.security.*}).
 *
 * @param corsAllowedOrigins browser origins allowed to call the API (the Angular app)
 * @param services           services listed by {@code /api/system/health}, in display order
 * @param authServiceUrl     where to ask auth-service about sessions; empty: found through Eureka
 * @param sessionCheck       how long an answer about a session is kept: a session that ends, and a token made too
 *                           old by a change to its user, stop working within this time
 * @param proxyHops          proxies in front of the gateway that add the browser's address to X-Forwarded-For (the
 *                           UI's nginx or scripts/serve-ui.mjs: 1); believed only from loopback or a private network.
 *                           0: the address is always the one the request came from
 * @param signInLimit        sign-in attempts a minute from one address; 0: no limit
 * @param requestLimit       other requests a minute per signed-in user, or per address before signing in; 0: no
 *                           limit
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
        List<String> services,

        String authServiceUrl,

        @DefaultValue("30s") Duration sessionCheck,
        @DefaultValue("1") int proxyHops,
        @DefaultValue("20") int signInLimit,
        @DefaultValue("1200") int requestLimit) {}
