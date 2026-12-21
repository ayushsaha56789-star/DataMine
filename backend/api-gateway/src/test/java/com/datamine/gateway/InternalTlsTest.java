package com.datamine.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.keys.TlsEnvironmentPostProcessor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * With TLS between the services ({@code DATAMINE_INTERNAL_TLS=on}): the gateway answers HTTPS with the services'
 * certificate, and checks sessions with auth-service and routes to the services over HTTPS that trusts the
 * installation's own authority. The stand-in service answers HTTPS only, with a certificate from that authority.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "eureka.client.service-url.defaultZone=http://localhost:1/eureka/",
            "DATAMINE_INTERNAL_TLS=on",
            "DATAMINE_TLS_DIR=" + InternalTlsTest.FOLDER
        })
class InternalTlsTest {

    static final String FOLDER = "target/internal-tls-test";

    private static final String SECRET = "test-only-jwt-secret-for-the-automated-tests";
    private static final String INTERNAL_KEY = "test-only-internal-key-for-tests";
    private static final String SESSION = "tls-session";
    private static final AtomicInteger ASKED = new AtomicInteger();

    /** Made before the stand-in starts; the gateway finds them up to date. */
    private static final Path TLS = certificates();

    private static final HttpsServer SERVICE = service();

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        String url = "https://localhost:" + SERVICE.getAddress().getPort();
        registry.add("datamine.gateway.auth-service-url", () -> url);
        registry.add("spring.cloud.discovery.client.simple.instances.schema-service[0].uri", () -> url);
    }

    @AfterAll
    static void stopService() {
        SERVICE.stop(0);
    }

    @LocalServerPort
    int port;

    @Test
    void theGatewayAnswersHttpsOnly() throws Exception {
        HttpClient client = HttpClient.newBuilder().sslContext(trusting()).build();
        HttpResponse<String> health = client.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/actuator/health"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"UP\"");

        assertThatThrownBy(() -> HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString()))
                .isInstanceOf(IOException.class);
    }

    @Test
    void sessionsAreCheckedAndRequestsRoutedOverHttps() throws Exception {
        HttpClient client = HttpClient.newBuilder().sslContext(trusting()).build();
        int before = ASKED.get();
        HttpResponse<String> r = client.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/api/schema/echo"))
                        .header("Authorization", "Bearer " + token())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).isEqualTo("{\"overTls\":true}");
        assertThat(ASKED.get()).as("sessions asked about").isGreaterThan(before);
    }

    private static Path certificates() {
        Path folder = Path.of(FOLDER);
        FileSystemUtils.deleteRecursively(folder.toFile());
        new TlsEnvironmentPostProcessor(Supplier::get)
                .postProcessEnvironment(
                        new MockEnvironment()
                                .withProperty("DATAMINE_INTERNAL_TLS", "on")
                                .withProperty("DATAMINE_TLS_DIR", FOLDER),
                        null);
        return folder;
    }

    private static HttpsServer service() {
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            String key = Files.readString(TLS.resolve("service.key"))
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----|\\s", "");
            store.setKeyEntry(
                    "service",
                    KeyFactory.getInstance("EC")
                            .generatePrivate(
                                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(key))),
                    new char[0],
                    new Certificate[] {certificate("service.crt")});
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, new char[0]);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys.getKeyManagers(), null, null);

            HttpsServer server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(context));
            server.createContext("/api/schema/echo", exchange -> answer(exchange, 200, "{\"overTls\":true}"));
            server.createContext("/internal/auth/sessions/", exchange -> {
                ASKED.incrementAndGet();
                String sid = exchange.getRequestURI().getPath().substring("/internal/auth/sessions/".length());
                if (INTERNAL_KEY.equals(exchange.getRequestHeaders().getFirst("X-Internal-Key"))
                        && sid.equals(SESSION)) {
                    answer(exchange, 200, "{\"sessionId\":\"" + sid + "\",\"userId\":7,\"tokenVersion\":0}");
                } else {
                    answer(exchange, 404, "{}");
                }
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("The HTTPS stand-in did not start", e);
        }
    }

    private static SSLContext trusting() throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("ca", certificate("ca.crt"));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }

    private static Certificate certificate(String file) throws Exception {
        return CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(TLS.resolve(file))));
    }

    private static String token() {
        NimbusJwtEncoder encoder = NimbusJwtEncoder.withSecretKey(
                        new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256)
                .build();
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject("tester")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim("perms", List.of("SCHEMA_READ"))
                .claims(c -> c.putAll(Map.of("sid", SESSION, "ver", 0)))
                .build();
        return encoder.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static void answer(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
