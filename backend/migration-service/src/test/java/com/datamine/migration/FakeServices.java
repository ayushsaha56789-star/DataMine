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
 * Stands in for connection-service ({@code GET /internal/connections/{id}}, recording the headers it receives) and
 * for schema-service's custom type rules ({@code GET /internal/mapping-rules}).
 */
final class FakeServices {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final Map<String, Map<String, Object>> connections = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    volatile java.util.List<Map<String, Object>> rules = java.util.List.of();
    volatile String lastInternalKey;
    volatile String lastAuthorization;

    private FakeServices() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/connections/", this::handle);
        server.createContext("/internal/mapping-rules", exchange -> send(exchange, 200, rules));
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
