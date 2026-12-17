package com.datamine.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Gateway security, CORS, error messages and system health, with no services registered. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"eureka.client.enabled=false", "eureka.client.service-url.defaultZone=http://localhost:1/eureka/"
        })
class GatewayApiTest {

    private static final String SECRET = "dev-only-jwt-secret-change-me-0123456789abcdef";

    @LocalServerPort
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void apiNeedsAToken() throws Exception {
        HttpResponse<String> r = send(get("/api/users"));
        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(r.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(json(r).get("detail").asString()).isEqualTo("Please sign in to continue");
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() throws Exception {
        String forged = token(List.of("SYSTEM_MONITOR"), "another-secret-that-is-long-enough-0123456789");
        HttpResponse<String> r = send(get("/api/system/health").header("Authorization", "Bearer " + forged));
        assertThat(r.statusCode()).isEqualTo(401);
    }

    @Test
    void tokensForServicesActingForAUserAreRejected() throws Exception {
        // auth-service gives these to migration-service for scheduled runs; they never work through the gateway.
        String runAs = token(List.of("SYSTEM_MONITOR"), SECRET, Map.of("run_as", "schedule of migration 7"));
        HttpResponse<String> r = send(get("/api/system/health").header("Authorization", "Bearer " + runAs));
        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(r.headers().firstValue("Content-Type")).hasValue("application/problem+json");

        String plain = token(List.of("SYSTEM_MONITOR"), SECRET);
        assertThat(send(get("/api/system/health").header("Authorization", "Bearer " + plain))
                        .statusCode())
                .isEqualTo(200);
    }

    @Test
    void stoppedServiceGivesAClearMessage() throws Exception {
        HttpResponse<String> r = send(
                get("/api/connections").header("Authorization", "Bearer " + token(List.of("CONNECTION_READ"), SECRET)));
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(json(r).get("detail").asString()).startsWith("connection-service is not running");
    }

    @Test
    void unknownPathsAreNotRouted() throws Exception {
        String token = token(List.of("DASHBOARD_VIEW"), SECRET);
        assertThat(send(get("/api/nothing-here").header("Authorization", "Bearer " + token))
                        .statusCode())
                .isEqualTo(404);
        assertThat(send(get("/internal/audit").header("Authorization", "Bearer " + token))
                        .statusCode())
                .isEqualTo(403);
    }

    @Test
    void systemHealthNeedsSystemMonitorAndListsEveryService() throws Exception {
        HttpResponse<String> denied = send(get("/api/system/health")
                .header("Authorization", "Bearer " + token(List.of("DASHBOARD_VIEW"), SECRET)));
        assertThat(denied.statusCode()).isEqualTo(403);

        HttpResponse<String> r = send(get("/api/system/health")
                .header("Authorization", "Bearer " + token(List.of("SYSTEM_MONITOR"), SECRET)));
        assertThat(r.statusCode()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.get("status").asString()).isEqualTo("DOWN");
        assertThat(body.get("services").size()).isEqualTo(6);
        assertThat(body.get("services").get(1).get("name").asString()).isEqualTo("api-gateway");
        assertThat(body.get("services").get(1).get("status").asString()).isEqualTo("UP");
        assertThat(body.get("services").get(2).get("status").asString()).isEqualTo("DOWN");
    }

    @Test
    void corsPreflightFromTheUiIsAllowed() throws Exception {
        // The dev server can be opened as localhost or 127.0.0.1; both are allowed by default.
        for (String origin : new String[] {"http://localhost:4200", "http://127.0.0.1:4200"}) {
            HttpRequest preflight = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/users"))
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "authorization,content-type")
                    .build();
            HttpResponse<String> r = send(preflight);
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).hasValue(origin);
        }

        HttpRequest evil = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/users"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://evil.example")
                .header("Access-Control-Request-Method", "POST")
                .build();
        assertThat(send(evil).statusCode()).isEqualTo(403);
    }

    private HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET();
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return send(request.build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.builder().build().readTree(response.body());
    }

    private static String token(List<String> permissions, String secret) {
        return token(permissions, secret, Map.of());
    }

    private static String token(List<String> permissions, String secret, Map<String, Object> extra) {
        NimbusJwtEncoder encoder = NimbusJwtEncoder.withSecretKey(
                        new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256)
                .build();
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject("tester")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim("perms", permissions)
                .claims(c -> c.putAll(extra))
                .build();
        return encoder.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
