package com.datamine.migration;

import com.datamine.common.security.JwtClaims;
import com.datamine.common.security.Permission;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Calls the service over real HTTP with tokens signed like auth-service signs them (the test secret in config/application.properties). */
final class ApiClient {

    static final String JWT_SECRET = "test-only-jwt-secret-for-the-automated-tests";
    static final String INTERNAL_KEY = "test-only-internal-key-for-tests";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final NimbusJwtEncoder ENCODER = NimbusJwtEncoder.withSecretKey(JwtClaims.signingKey(JWT_SECRET))
            .algorithm(MacAlgorithm.HS256)
            .build();

    record Response(int status, JsonNode body, HttpHeaders headers) {
        String detail() {
            return body == null || body.get("detail") == null
                    ? null
                    : body.get("detail").asString();
        }

        String error(String field) {
            JsonNode errors = body == null ? null : body.get("errors");
            return errors == null || errors.get(field) == null
                    ? null
                    : errors.get(field).asString();
        }
    }

    private final RestClient http;

    ApiClient(int port) {
        this.http = RestClient.create("http://localhost:" + port);
    }

    static String token(String username, Permission... permissions) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject(username)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim(JwtClaims.USER_ID, 1L)
                .claim(JwtClaims.ROLES, List.of("TEST"))
                .claim(
                        JwtClaims.PERMISSIONS,
                        Arrays.stream(permissions).map(Enum::name).toList())
                .build();
        return ENCODER.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** A token like auth-service gives a DataMine service acting for {@code username} (a scheduled run). */
    static String runAsToken(String username, List<String> permissions, String purpose) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject(username)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .claim(JwtClaims.USER_ID, 7L)
                .claim(JwtClaims.ROLES, List.of("OPERATOR"))
                .claim(JwtClaims.PERMISSIONS, permissions)
                .claim(JwtClaims.RUN_AS, purpose)
                .build();
        return ENCODER.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** A token of a user who has not chosen their own password yet ({@link JwtClaims#MUST_CHANGE_PASSWORD}). */
    static String mustChangePasswordToken(String username, Permission... permissions) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("datamine")
                .subject(username)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim(JwtClaims.USER_ID, 8L)
                .claim(JwtClaims.ROLES, List.of("OPERATOR"))
                .claim(
                        JwtClaims.PERMISSIONS,
                        Arrays.stream(permissions).map(Enum::name).toList())
                .claim(JwtClaims.MUST_CHANGE_PASSWORD, true)
                .build();
        return ENCODER.encode(JwtEncoderParameters.from(
                        JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    static String admin() {
        return token("admin", Permission.values());
    }

    Response call(HttpMethod method, String path, Object body, String token) {
        return call(method, path, body, token, Map.of());
    }

    Response call(HttpMethod method, String path, Object body, String token, Map<String, String> headers) {
        RestClient.RequestBodySpec spec = http.method(method).uri(path);
        if (token != null) spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        headers.forEach(spec::header);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        return spec.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            return new Response(res.getStatusCode().value(), bytes.length == 0 ? null : read(bytes), res.getHeaders());
        });
    }

    private static JsonNode read(byte[] bytes) throws IOException {
        return JSON.readTree(bytes);
    }
}
