package com.datamine.common.client;

import com.datamine.common.web.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * Fetches connection credentials from connection-service on behalf of the signed-in user: the user's token is
 * relayed, so connection-service applies CONNECTION_USE itself, and the internal key proves the caller is a
 * DataMine service. Failures become problem details the user can act on.
 */
public class ConnectionDirectory {

    private static final Logger log = LoggerFactory.getLogger(ConnectionDirectory.class);
    private static final ParameterizedTypeReference<Map<String, Object>> PROBLEM =
            new ParameterizedTypeReference<>() {};

    private final ServiceClients clients;
    private final String serviceId;
    private final String serviceUrl;

    /**
     * @param serviceUrl fixed address of connection-service, or null/blank to find it through Eureka
     */
    public ConnectionDirectory(ServiceClients clients, String serviceId, String serviceUrl) {
        this.clients = clients;
        this.serviceId = serviceId;
        this.serviceUrl = serviceUrl;
    }

    public ConnectionCredentials get(String id) {
        RestClient client =
                serviceUrl == null || serviceUrl.isBlank() ? clients.forService(serviceId) : clients.forUrl(serviceUrl);
        try {
            return client.get().uri("/internal/connections/{id}", id).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status == 200) return response.bodyTo(ConnectionCredentials.class);
                String detail = null;
                try {
                    Map<String, Object> problem = response.bodyTo(PROBLEM);
                    if (problem != null && problem.get("detail") != null)
                        detail = String.valueOf(problem.get("detail"));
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
            log.warn("Cannot reach {}: {}", serviceId, e.toString());
            throw unavailable(rootCause(e));
        }
    }

    private ApiException unavailable(String why) {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                serviceId + " is not running or not reachable, so the connection details cannot be read (" + why + ")");
    }

    /** "Connection refused" rather than the HTTP client's wrapper text. */
    private static String rootCause(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }
}
