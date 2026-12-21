package com.datamine.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * How often one client may sign in and call the API, with low limits: 3 sign-in attempts and 5 other requests a
 * minute. A stand-in plays auth-service (every session is on, every sign-in and renewal fails) and schema-service.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "eureka.client.service-url.defaultZone=http://localhost:1/eureka/",
            "datamine.gateway.sign-in-limit=3",
            "datamine.gateway.request-limit=5"
        })
class RateLimitTest {

    private static final String SECRET = "test-only-jwt-secret-for-the-automated-tests";
    private static final HttpServer SERVICES = services();

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        String url = "http://localhost:" + SERVICES.getAddress().getPort();
        registry.add("datamine.gateway.auth-service-url", () -> url);
        registry.add("spring.cloud.discovery.client.simple.instances.auth-service[0].uri", () -> url);
        registry.add("spring.cloud.discovery.client.simple.instances.schema-service[0].uri", () -> url);
    }

    @AfterAll
    static void stopServices() {
        SERVICES.stop(0);
    }

    @LocalServerPort
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void signingInIsLimitedPerAddress() throws Exception {
        for (int i = 1; i <= 3; i++)
            assertThat(signIn("203.0.113.1").statusCode()).isEqualTo(401);
        HttpResponse<String> limited = signIn("203.0.113.1");
        assertThat(limited.statusCode()).isEqualTo(429);
        // one more each 20 seconds
        assertThat(limited.headers().firstValue("Retry-After")).hasValue("20");
        assertThat(limited.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        JsonNode body = json(limited);
        assertThat(body.get("detail").asString())
                .isEqualTo("Too many sign-in attempts from your address. Wait 20 seconds before trying again.");
        assertThat(body.get("retryAfterSeconds").asInt()).isEqualTo(20);

        // another address signs in as usual, and so do the signed-in users at this one
        assertThat(signIn("203.0.113.2").statusCode()).isEqualTo(401);
        assertThat(send(echo(token("ida"), "203.0.113.1")).statusCode()).isEqualTo(200);
    }

    @Test
    void otherRequestsAreLimitedPerUser() throws Exception {
        String joe = token("joe");
        for (int i = 1; i <= 5; i++)
            assertThat(send(echo(joe, null)).statusCode()).isEqualTo(200);
        HttpResponse<String> limited = send(echo(joe, null));
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).hasValue("12");
        assertThat(json(limited).get("detail").asString())
                .isEqualTo("Too many requests. Wait 12 seconds before trying again.");
        // the user is counted, wherever they are; someone else is not affected
        assertThat(send(echo(joe, "198.51.100.7")).statusCode()).isEqualTo(429);
        assertThat(send(echo(token("kim"), null)).statusCode()).isEqualTo(200);
    }

    @Test
    void requestsBeforeSigningInAreLimitedPerAddress() throws Exception {
        for (int i = 1; i <= 5; i++)
            assertThat(renew("192.0.2.10").statusCode()).isEqualTo(401);
        assertThat(renew("192.0.2.10").statusCode()).isEqualTo(429);
        assertThat(renew("192.0.2.11").statusCode()).isEqualTo(401);
    }

    @Test
    void preflightsAndHealthProbesAreNotCounted() throws Exception {
        for (int i = 0; i < 8; i++) {
            HttpResponse<String> health = send(HttpRequest.newBuilder(uri("/actuator/health"))
                    .header("X-Forwarded-For", "192.0.2.20")
                    .GET());
            assertThat(health.statusCode()).isIn(200, 503);
            HttpResponse<String> preflight = send(HttpRequest.newBuilder(uri("/api/users"))
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("X-Forwarded-For", "192.0.2.20")
                    .header("Origin", "http://localhost:4200")
                    .header("Access-Control-Request-Method", "GET"));
            assertThat(preflight.statusCode()).isEqualTo(200);
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private HttpResponse<String> signIn(String address) throws Exception {
        return send(HttpRequest.newBuilder(uri("/api/auth/login"))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", address)
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"ida\",\"password\":\"guess\"}")));
    }

    private HttpResponse<String> renew(String address) throws Exception {
        return send(HttpRequest.newBuilder(uri("/api/auth/refresh"))
                .header("X-Forwarded-For", address)
                .POST(HttpRequest.BodyPublishers.noBody()));
    }

    private HttpRequest.Builder echo(String token, String address) {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(uri("/api/schema/echo")).header("Authorization", "Bearer " + token);
        if (address != null) request.header("X-Forwarded-For", address);
        return request.GET();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.builder().build().readTree(response.body());
    }

    /** A token of this user with a session the stand-in says is on. */
    private static String token(String username) {
        NimbusJwtEncoder encoder = NimbusJwtEncoder.withSecretKey(
                        new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256)
                .build();
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject(username)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim("perms", List.of("SCHEMA_READ"))
                .claim("sid", UUID.randomUUID().toString())
                .claim("ver", 0)
                .build();
        return encoder.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** auth-service as far as these requests go, and schema-service's echo. */
    private static HttpServer services() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/internal/auth/sessions/", exchange -> {
                String sid = exchange.getRequestURI().getPath().substring("/internal/auth/sessions/".length());
                answer(exchange, 200, "{\"sessionId\":\"" + sid + "\",\"userId\":7,\"tokenVersion\":0}");
            });
            server.createContext("/api/auth/", exchange -> answer(exchange, 401, "{\"detail\":\"Not signed in\"}"));
            server.createContext("/api/schema/echo", exchange -> answer(exchange, 200, "{}"));
            server.start();
            return server;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void answer(HttpExchange exchange, int status, String json) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
