package com.datamine.migration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stands in for connection-service ({@code GET /internal/connections/{id}}, recording the headers it receives), for
 * schema-service's custom type rules ({@code GET /internal/mapping-rules}) and for auth-service's tokens for scheduled
 * runs ({@code POST /internal/auth/run-as}).
 */
final class FakeServices {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final Map<String, Map<String, Object>> connections = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    volatile java.util.List<Map<String, Object>> rules = java.util.List.of();
    private final Map<String, Integer> runAsFailures = new ConcurrentHashMap<>();
    final java.util.List<String> runAsRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String lastInternalKey;
    volatile String lastAuthorization;

    private FakeServices() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/connections/", this::handle);
        server.createContext("/internal/mapping-rules", exchange -> send(exchange, 200, rules));
        server.createContext("/internal/auth/run-as", this::runAs);
        server.start();
    }

    static FakeServices start() {
        try {
            return new FakeServices();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void put(
            String id, String name, String type, String host, int port, String database, String user, String password) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("id", id);
        c.put("name", name);
        c.put("type", type);
        c.put("host", host);
        c.put("port", port);
        c.put("database", database);
        c.put("username", user);
        c.put("password", password);
        c.put("defaultSchema", null);
        c.put("ssl", false);
        c.put("oracleConnectMode", null);
        c.put("jdbcUrlOverride", null);
        c.put("properties", Map.of());
        c.put("jdbcUrl", "jdbc:x");
        connections.put(id, c);
    }

    void fail(String id, int status) {
        failures.put(id, status);
    }

    void recover(String id) {
        failures.remove(id);
    }

    /** auth-service answers {@code status} when asked for a token of {@code username}. */
    void failRunAs(String username, int status) {
        runAsFailures.put(username, status);
    }

    void recoverRunAs(String username) {
        runAsFailures.remove(username);
    }

    @SuppressWarnings("unchecked")
    private void runAs(HttpExchange exchange) throws IOException {
        Map<String, Object> body = JSON.readValue(exchange.getRequestBody(), Map.class);
        String username = String.valueOf(body.get("username"));
        runAsRequests.add(username);
        if (!ApiClient.INTERNAL_KEY.equals(exchange.getRequestHeaders().getFirst("X-Internal-Key"))) {
            send(exchange, 403, Map.of("status", 403, "detail", "The internal key is missing"));
            return;
        }
        Integer failure = runAsFailures.get(username);
        if (failure != null) {
            send(
                    exchange,
                    failure,
                    Map.of("status", failure, "detail", "Fake run-as failure " + failure + " for " + username));
            return;
        }
        java.util.List<String> permissions = (java.util.List<String>) body.get("permissions");
        String token = ApiClient.runAsToken(username, permissions, String.valueOf(body.get("purpose")));
        send(
                exchange,
                200,
                Map.of("accessToken", token, "expiresIn", 60, "username", username, "permissions", permissions));
    }

    private void handle(HttpExchange exchange) throws IOException {
        lastInternalKey = exchange.getRequestHeaders().getFirst("X-Internal-Key");
        lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
        String id = exchange.getRequestURI().getPath().substring("/internal/connections/".length());
        Integer failure = failures.get(id);
        if (failure != null) {
            send(exchange, failure, Map.of("status", failure, "detail", "Fake failure " + failure + " for " + id));
            return;
        }
        Map<String, Object> c = connections.get(id);
        if (c == null) {
            send(exchange, 404, Map.of("status", 404, "detail", "Connection " + id + " was not found"));
            return;
        }
        send(exchange, 200, c);
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .set("Content-Type", status == 200 ? "application/json" : "application/problem+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
