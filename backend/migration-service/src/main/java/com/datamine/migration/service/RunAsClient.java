package com.datamine.migration.service;

import com.datamine.common.client.ServiceClients;
import com.datamine.common.security.Permission;
import com.datamine.migration.config.MigrationProperties;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Asks auth-service for a short-lived token of a schedule's owner, with the owner's permissions as they are now. A
 * {@link OwnerProblem} means the owner cannot run the migration (gone, disabled, or a permission lost); an
 * {@link Unavailable} means auth-service did not answer, and the run is tried again later.
 */
@Component
public class RunAsClient {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};

    /** The owner's token and the permissions it carries. */
    public record Grant(String token, String username, List<String> permissions) {}

    public static class OwnerProblem extends RuntimeException {
        public OwnerProblem(String message) {
            super(message);
        }
    }

    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    private final ServiceClients clients;
    private final MigrationProperties properties;

    public RunAsClient(ServiceClients clients, MigrationProperties properties) {
        this.clients = clients;
        this.properties = properties;
    }

    public Grant runAs(String username, List<Permission> permissions, String purpose) {
        String url = properties.authServiceUrl();
        RestClient client = url == null || url.isBlank() ? clients.forService("auth-service") : clients.forUrl(url);
        Map<String, Object> body = Map.of(
                "username", username,
                "permissions", permissions.stream().map(Enum::name).toList(),
                "purpose", purpose);
        try {
            return client.post().uri("/internal/auth/run-as").body(body).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                Map<String, Object> answer;
                try {
                    answer = response.bodyTo(MAP);
                } catch (RuntimeException unreadable) {
                    answer = null;
                }
                if (status == 200 && answer != null && answer.get("accessToken") instanceof String token) {
                    @SuppressWarnings("unchecked")
                    List<String> granted =
                            answer.get("permissions") instanceof List<?> list ? (List<String>) list : List.of();
                    return new Grant(token, username, granted);
                }
                String detail = answer != null && answer.get("detail") != null
                        ? String.valueOf(answer.get("detail"))
                        : "auth-service answered " + status;
                if (status == 403 || status == 404 || status == 409) throw new OwnerProblem(detail);
                throw new Unavailable("auth-service answered " + status + ": " + detail);
            });
        } catch (OwnerProblem | Unavailable e) {
            throw e;
        } catch (RuntimeException e) {
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            throw new Unavailable("auth-service is not reachable ("
                    + (root.getMessage() != null
                            ? root.getMessage()
                            : root.getClass().getSimpleName()) + ")");
        }
    }
}
