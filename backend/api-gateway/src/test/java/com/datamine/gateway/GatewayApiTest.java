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
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gateway security, sign-in sessions, CORS, error messages and system health, with a stand-in for the one auth-service
 * endpoint the gateway itself calls (what it says about a session). The only service registered is schema-service,
 * whose route leads to the same stand-in, to see what a service is sent.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "eureka.client.service-url.defaultZone=http://localhost:1/eureka/",
            "datamine.gateway.session-check=2s",
            "datamine.metrics.token=" + GatewayApiTest.METRICS_TOKEN
        })
class GatewayApiTest {

    static final String METRICS_TOKEN = "test-only-metrics-token-0123456789";

    private static final String SECRET = "test-only-jwt-secret-for-the-automated-tests";
    private static final String INTERNAL_KEY = "test-only-internal-key-for-tests";
    private static final Duration SESSION_CHECK = Duration.ofSeconds(2);

    /** The sessions the stand-in knows, with their user's token version; any other has ended. */
    private static final Map<String, Integer> SESSIONS = new ConcurrentHashMap<>();
    /** How often the gateway asked about each session. */
    private static final Map<String, AtomicInteger> ASKED = new ConcurrentHashMap<>();
    /** A session id the stand-in fails on, as an auth-service that is in trouble would. */
    private static final String BROKEN = "broken-session";
    /** A session the stand-in answers as auth-service does when the gateway's internal key is not its own. */
    private static final String OTHER_KEY = "other-key-session";

    private static final HttpServer AUTH_SERVICE = authService();

    @DynamicPropertySource
    static void authServiceUrl(DynamicPropertyRegistry registry) {
        registry.add(
                "datamine.gateway.auth-service-url",
                () -> "http://localhost:" + AUTH_SERVICE.getAddress().getPort());
        // schema-service's route leads to the stand-in, which answers with the forwarded headers it was sent
        registry.add(
                "spring.cloud.discovery.client.simple.instances.schema-service[0].uri",
                () -> "http://localhost:" + AUTH_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopAuthService() {
        AUTH_SERVICE.stop(0);
    }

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
    void apiAnswersAreDataThatNoPageMayRunOrFrame() throws Exception {
        HttpResponse<String> refused = send(get("/api/users"));
        HttpResponse<String> routed = send(
                get("/api/schema/echo").header("Authorization", "Bearer " + token(List.of("SCHEMA_READ"), SECRET)));
        assertThat(routed.statusCode()).isEqualTo(200);
        for (HttpResponse<String> r : List.of(refused, routed)) {
            assertThat(r.headers().firstValue("Content-Security-Policy"))
                    .hasValue("default-src 'none'; frame-ancestors 'none'");
            assertThat(r.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
            assertThat(r.headers().firstValue("X-Frame-Options")).hasValue("DENY");
            assertThat(r.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
            assertThat(r.headers().firstValue("Cross-Origin-Resource-Policy")).hasValue("same-origin");
            assertThat(r.headers().firstValue("Cache-Control"))
                    .hasValueSatisfying(v -> assertThat(v).contains("no-store"));
            // the UI's web server decides about Strict-Transport-Security: it knows the address the browser used
            assertThat(r.headers().firstValue("Strict-Transport-Security")).isEmpty();
        }
    }

    @Test
    void eachRequestHasATraceThatTheServicesContinue() throws Exception {
        String token = token(List.of("SCHEMA_READ"), SECRET);
        HttpResponse<String> routed = send(get("/api/schema/echo").header("Authorization", "Bearer " + token));
        assertThat(routed.statusCode()).isEqualTo(200);
        String trace = routed.headers().firstValue("X-Trace-Id").orElseThrow();
        assertThat(trace).matches("[0-9a-f]{32}");
        // the service is sent the same trace (W3C traceparent), so its log lines and spans join it
        assertThat(field(json(routed), "traceparent")).startsWith("00-" + trace + "-");

        // the gateway's own answers: the id in the body and in the header, a new one each request
        HttpResponse<String> refused = send(get("/api/users"));
        String refusedTrace = refused.headers().firstValue("X-Trace-Id").orElseThrow();
        assertThat(json(refused).get("traceId").asString()).isEqualTo(refusedTrace);
        assertThat(refusedTrace).matches("[0-9a-f]{32}").isNotEqualTo(trace);
        HttpResponse<String> unknown = send(get("/api/nowhere").header("Authorization", "Bearer " + token));
        assertThat(json(unknown).get("traceId").asString())
                .isEqualTo(unknown.headers().firstValue("X-Trace-Id").orElseThrow());
    }

    @Test
    void theMetricsNeedTheMetricsToken() throws Exception {
        HttpResponse<String> none = send(get("/actuator/prometheus"));
        assertThat(none.statusCode()).isEqualTo(401);
        assertThat(none.headers().firstValue("WWW-Authenticate")).hasValue("Bearer realm=\"metrics\"");
        assertThat(json(none).get("detail").asString()).contains("DATAMINE_METRICS_TOKEN");
        // a sign-in token is not the metrics token, not even an administrator's
        String admin = token(List.of("SYSTEM_MONITOR", "USER_MANAGE"), SECRET);
        assertThat(send(get("/actuator/prometheus").header("Authorization", "Bearer " + admin))
                        .statusCode())
                .isEqualTo(401);

        send(get("/api/users"));
        HttpResponse<String> scrape =
                send(get("/actuator/prometheus").header("Authorization", "Bearer " + METRICS_TOKEN));
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body())
                .contains("application=\"api-gateway\"")
                .contains("http_server_requests_seconds")
                .contains("jvm_memory_used_bytes");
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
    void aTokenWithoutASessionIsRefused() throws Exception {
        // DataMine 1.1's tokens have none: their users sign in again
        String old = plainToken(List.of("SYSTEM_MONITOR"), Map.of());
        HttpResponse<String> r = send(get("/api/system/health").header("Authorization", "Bearer " + old));
        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(json(r).get("detail").asString())
                .isEqualTo("Your session has expired or is not valid. Please sign in again.");
    }

    @Test
    void aSessionIsAskedAboutOnceInAWhileAndItsEndIsNoticedWithinThatTime() throws Exception {
        String sid = session(0);
        String token = token(List.of("SYSTEM_MONITOR"), sid, 0);
        for (int i = 0; i < 10; i++) assertThat(health(token)).isEqualTo(200);
        assertThat(ASKED.get(sid).get()).as("asked about the session").isLessThanOrEqualTo(2);

        SESSIONS.remove(sid); // signed out, say
        long start = System.nanoTime();
        int status = health(token);
        while (status == 200
                && System.nanoTime() - start < SESSION_CHECK.multipliedBy(3).toNanos()) {
            Thread.sleep(100);
            status = health(token);
        }
        assertThat(status).isEqualTo(401);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(SESSION_CHECK.plusSeconds(1));
    }

    @Test
    void aTokenOlderThanItsUsersLastChangeIsRefused() throws Exception {
        String sid = session(3); // the user's roles changed three times since the session began
        assertThat(health(token(List.of("SYSTEM_MONITOR"), sid, 2))).isEqualTo(401);
        assertThat(health(token(List.of("SYSTEM_MONITOR"), sid, 3))).isEqualTo(200);
    }

    @Test
    void aRenewedTokenAfterAChangeIsCheckedAgainAtOnce() throws Exception {
        String sid = session(0);
        String before = token(List.of("SYSTEM_MONITOR"), sid, 0);
        assertThat(health(before)).isEqualTo(200);

        SESSIONS.put(sid, 1); // a new password, say; the UI renews its token at once
        assertThat(health(token(List.of("SYSTEM_MONITOR"), sid, 1))).isEqualTo(200);
        // and the token from before stops at once too: the gateway knows the new version now
        assertThat(health(before)).isEqualTo(401);
    }

    @Test
    void whenAuthServiceCannotSayNoTokenIsTrusted() throws Exception {
        HttpResponse<String> r = send(get("/api/system/health")
                .header("Authorization", "Bearer " + token(List.of("SYSTEM_MONITOR"), BROKEN, 0)));
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(json(r).get("detail").asString()).startsWith("auth-service is not running");
    }

    @Test
    void anInternalKeyAuthServiceRefusesIsReportedAsSuch() throws Exception {
        HttpResponse<String> r = send(get("/api/system/health")
                .header("Authorization", "Bearer " + token(List.of("SYSTEM_MONITOR"), OTHER_KEY, 0)));
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(json(r).get("detail").asString())
                .startsWith("auth-service refused the gateway's internal key")
                .contains("DATAMINE_INTERNAL_KEY");
    }

    @Test
    void signingInRenewingAndSigningOutNeedNoTokenAndIgnoreAnOldOne() throws Exception {
        Instant now = Instant.now();
        String expired = sign(
                List.of(),
                SECRET,
                Map.of("iat", now.minusSeconds(900), "exp", now.minusSeconds(600), "sid", session(0)));
        for (String path : new String[] {"/api/auth/login", "/api/auth/refresh", "/api/auth/logout"}) {
            for (String authorization : new String[] {null, "Bearer " + expired, "Bearer not-a-token"}) {
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .POST(HttpRequest.BodyPublishers.noBody());
                if (authorization != null) request.header("Authorization", authorization);
                HttpResponse<String> r = send(request);
                // let through to auth-service, which is not registered here
                assertThat(r.statusCode()).as("%s with %s", path, authorization).isEqualTo(503);
                assertThat(json(r).get("detail").asString()).startsWith("auth-service is not running");
            }
        }
        // anywhere else a token is needed
        HttpResponse<String> me = send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/me"))
                .GET()
                .header("Authorization", "Bearer " + expired));
        assertThat(me.statusCode()).isEqualTo(401);
    }

    @Test
    void theBrowsersAddressAndProtocolReachTheServicesAndNothingElseOfTheProxies() throws Exception {
        String sid = session(0);
        String token = token(List.of(), sid, 0);
        // behind the UI's nginx, which ended HTTPS
        JsonNode seen = json(send(get("/api/schema/echo")
                .header("Authorization", "Bearer " + token)
                .header("X-Forwarded-For", "203.0.113.77")
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "datamine.example")
                .header("X-Forwarded-Port", "443")
                .header("X-Forwarded-Prefix", "/elsewhere")
                .header("Forwarded", "for=198.51.100.1;proto=https")
                .header("X-Internal-Key", INTERNAL_KEY)));
        // the address the proxy in front reported, and nothing else: the services believe the gateway
        assertThat(field(seen, "x-forwarded-for")).isEqualTo("203.0.113.77");
        // as it came: "https,http" would be plain HTTP to Tomcat, and the session cookie would never be Secure
        assertThat(field(seen, "x-forwarded-proto")).isEqualTo("https");
        for (String gone : new String[] {
            "x-forwarded-host", "x-forwarded-port", "x-forwarded-prefix", "forwarded", "x-internal-key"
        }) {
            assertThat(seen.has(gone)).as(gone).isFalse();
        }
        // with no proxy in front: the caller's own address, and no protocol to believe
        JsonNode direct = json(send(get("/api/schema/echo").header("Authorization", "Bearer " + token)));
        assertThat(field(direct, "x-forwarded-for")).isEqualTo("127.0.0.1");
        assertThat(direct.has("x-forwarded-proto")).isFalse();
        // what a browser wrote into the header itself, before the proxy added the address it saw, does not count
        JsonNode written = json(send(get("/api/schema/echo")
                .header("Authorization", "Bearer " + token)
                .header("X-Forwarded-For", "198.51.100.9, 203.0.113.77")));
        assertThat(field(written, "x-forwarded-for")).isEqualTo("203.0.113.77");
        // and something that is not an address leaves the one the request came from
        JsonNode name = json(send(get("/api/schema/echo")
                .header("Authorization", "Bearer " + token)
                .header("X-Forwarded-For", "evil.example")));
        assertThat(field(name, "x-forwarded-for")).isEqualTo("127.0.0.1");
    }

    @Test
    void aSignInThatMustChooseANewPasswordReachesOnlyThat() throws Exception {
        String sid = session(0);
        String mustChange =
                sign(List.of("SYSTEM_MONITOR", "SCHEMA_READ"), SECRET, Map.of("sid", sid, "ver", 0, "chpw", true));
        for (String path : new String[] {"/api/system/health", "/api/schema/echo", "/api/users"}) {
            HttpResponse<String> refused = send(get(path).header("Authorization", "Bearer " + mustChange));
            assertThat(refused.statusCode()).as(path).isEqualTo(403);
            assertThat(json(refused).get("detail").asString())
                    .isEqualTo("Choose a new password first: until then, your sign-in works only for changing the"
                            + " password.");
        }
        // who am I, and changing the password, pass on to auth-service (which is not running here)
        HttpResponse<String> me = send(get("/api/auth/me").header("Authorization", "Bearer " + mustChange));
        assertThat(me.statusCode()).isEqualTo(503);
        assertThat(json(me).get("detail").asString()).startsWith("auth-service is not running");
        HttpResponse<String> change =
                send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/change-password"))
                        .header("Authorization", "Bearer " + mustChange)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}")));
        assertThat(change.statusCode()).isEqualTo(503);

        // the same sign-in once the password is the user's own
        assertThat(send(get("/api/schema/echo").header("Authorization", "Bearer " + token(List.of(), sid, 0)))
                        .statusCode())
                .isEqualTo(200);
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
            // the session cookie may go with the request (renewing and signing out need it)
            assertThat(r.headers().firstValue("Access-Control-Allow-Credentials"))
                    .hasValue("true");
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

    private int health(String token) throws Exception {
        return send(get("/api/system/health").header("Authorization", "Bearer " + token))
                .statusCode();
    }

    /** A token of a new session the stand-in knows (at token version 0), signed with this secret. */
    private static String token(List<String> permissions, String secret) {
        return token(permissions, secret, Map.of());
    }

    private static String token(List<String> permissions, String secret, Map<String, Object> extra) {
        Map<String, Object> claims = new HashMap<>(extra);
        claims.put("sid", session(0));
        claims.put("ver", 0);
        return sign(permissions, secret, claims);
    }

    private static String token(List<String> permissions, String sid, int version) {
        return sign(permissions, SECRET, Map.of("sid", sid, "ver", version));
    }

    /** A token signed with the right secret but no session (as DataMine 1.1 made them). */
    private static String plainToken(List<String> permissions, Map<String, Object> extra) {
        return sign(permissions, SECRET, extra);
    }

    private static String sign(List<String> permissions, String secret, Map<String, Object> extra) {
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

    /** A field's text, or null when it is missing. */
    private static String field(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null ? null : value.asString();
    }

    /** A session the stand-in knows from now on. */
    private static String session(int tokenVersion) {
        String sid = UUID.randomUUID().toString();
        SESSIONS.put(sid, tokenVersion);
        return sid;
    }

    /** auth-service's GET /internal/auth/sessions/{id}, as far as the gateway uses it. */
    private static HttpServer authService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/api/schema/echo", exchange -> {
                Map<String, String> seen = new HashMap<>();
                exchange.getRequestHeaders().forEach((name, values) -> {
                    String n = name.toLowerCase(Locale.ROOT);
                    if (n.startsWith("x-forwarded")
                            || n.equals("forwarded")
                            || n.equals("x-internal-key")
                            || n.equals("traceparent")) {
                        seen.put(n, String.join(",", values));
                    }
                });
                answer(exchange, 200, JsonMapper.shared().writeValueAsString(seen));
            });
            server.createContext("/internal/auth/sessions/", exchange -> {
                String sid = exchange.getRequestURI().getPath().substring("/internal/auth/sessions/".length());
                ASKED.computeIfAbsent(sid, k -> new AtomicInteger()).incrementAndGet();
                if (!INTERNAL_KEY.equals(exchange.getRequestHeaders().getFirst("X-Internal-Key"))
                        || sid.equals(OTHER_KEY)) {
                    answer(exchange, 403, "{\"detail\":\"This endpoint is only for DataMine services\"}");
                } else if (sid.equals(BROKEN)) {
                    answer(exchange, 500, "{}");
                } else if (SESSIONS.containsKey(sid)) {
                    answer(
                            exchange,
                            200,
                            "{\"sessionId\":\"" + sid + "\",\"userId\":7,\"tokenVersion\":" + SESSIONS.get(sid) + "}");
                } else {
                    answer(exchange, 404, "{\"detail\":\"Session " + sid + " not found\"}");
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void answer(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
