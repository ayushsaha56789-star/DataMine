package com.datamine.migration.service;

import com.datamine.common.client.ServiceClients;
import com.datamine.dialect.types.TypeMappingRule;
import com.datamine.migration.config.MigrationProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/**
 * Reads the custom type-mapping rules from schema-service, so tables a migration creates follow the same rules as
 * schema sync. Best effort: without schema-service the built-in mapping is used and the caller logs a warning.
 */
@Component
public class RuleClient {

    private static final Logger log = LoggerFactory.getLogger(RuleClient.class);
    private static final ParameterizedTypeReference<List<TypeMappingRule>> RULES =
            new ParameterizedTypeReference<>() {};

    /** The rules, or null when schema-service could not be reached. */
    public record Rules(List<TypeMappingRule> rules, boolean available) {}

    private final ServiceClients clients;
    private final MigrationProperties properties;

    public RuleClient(ServiceClients clients, MigrationProperties properties) {
        this.clients = clients;
        this.properties = properties;
    }

    public Rules fetch() {
        String url = properties.schemaServiceUrl();
        RestClient client = url == null || url.isBlank() ? clients.forService("schema-service") : clients.forUrl(url);
        try {
            List<TypeMappingRule> rules =
                    client.get().uri("/internal/mapping-rules").retrieve().body(RULES);
            return new Rules(rules == null ? List.of() : List.copyOf(rules), true);
        } catch (RuntimeException e) {
            log.warn("Custom type rules are not available: {}", e.toString());
            return new Rules(List.of(), false);
        }
    }
}
