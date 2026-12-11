package com.datamine.schema.client;

import com.datamine.common.client.ServiceClients;
import com.datamine.common.web.ApiException;
import com.datamine.schema.config.SchemaProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * Fetches connection credentials from connection-service on behalf of the signed-in user: the user's token is
 * relayed, so connection-service applies CONNECTION_USE itself, and the internal key proves the caller is a
 * DataMine service.
 */
@Component
public class ConnectionDirectory {

    private static final Logger log = LoggerFactory.getLogger(ConnectionDirectory.class);
    private static final String SERVICE = "connection-service";
    private static final ParameterizedTypeReference<Map<String, Object>> PROBLEM =
            new ParameterizedTypeReference<>() {};

    private final ServiceClients clients;
    private final SchemaProperties properties;

    public ConnectionDirectory(ServiceClients clients, SchemaProperties properties) {
        this.clients = clients;
        this.properties = properties;
    }

    public RemoteConnection get(String id) {
        RestClient client = properties.connectionServiceUrl() == null
                        || properties.connectionServiceUrl().isBlank()
                ? clients.forService(SERVICE)
                : clients.forUrl(properties.connectionServiceUrl());
        try {
            return client.get().uri("/internal/connections/{id}", id).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status == 200) return response.bodyTo(RemoteConnection.class);
                String detail = null;
                try {
                    detail = detail(response.bodyTo(PROBLEM));
                } catch (RuntimeException unreadable) {
                    // no problem body: the status alone decides
                }
                throw switch (status) {
                    case 404 -> ApiException.notFound("Connection", id);
                    case 401 -> ApiException.unauthorized("Please sign in again");
                    case 403 -> ApiException.forbidden("You do not have permission to use connection " + id);
                    case 409 -> ApiException.conflict(detail != null ? detail : "Connection " + id + " cannot be used");
                    default -> unavailable("it answered " + status + (detail == null ? "" : ": " + detail));
                };
            });
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Cannot reach {}: {}", SERVICE, e.toString());
            throw unavailable(rootCause(e));
        }
    }

    /** "Connection refused" rather than the HTTP client's wrapper text. */
    private static String rootCause(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }

    private static ApiException unavailable(String why) {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                SERVICE + " is not running or not reachable, so the connection details cannot be read (" + why + ")");
    }

    private static String detail(Map<String, Object> problem) {
        return problem == null || problem.get("detail") == null ? null : String.valueOf(problem.get("detail"));
    }
}
