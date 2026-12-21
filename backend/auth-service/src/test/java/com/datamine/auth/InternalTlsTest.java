package com.datamine.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.common.client.ServiceClients;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;

import java.util.Map;

/**
 * With TLS between the services ({@code DATAMINE_INTERNAL_TLS=on}) a service answers HTTPS only, with the services'
 * certificate, and the other services' clients trust the installation's own authority. The session cookie still
 * follows the browser's protocol, as the proxies in front report it.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:internal-tls-test;DB_CLOSE_DELAY=-1",
            "datamine.auth.admin-password=test-only-tls-Admin-1",
            "DATAMINE_INTERNAL_TLS=on",
            "DATAMINE_TLS_DIR=target/internal-tls-test"
        })
class InternalTlsTest {

    @Autowired
    ServiceClients clients;

    @LocalServerPort
    int port;

    @Test
    void theServiceAnswersHttpsThatTheOtherServicesTrust() {
        String health = clients.forUrl("https://localhost:" + port)
                .get()
                .uri("/actuator/health")
                .retrieve()
                .body(String.class);
        assertThat(health).contains("\"UP\"");

        assertThatThrownBy(() -> clients.forUrl("http://localhost:" + port)
                        .get()
                        .uri("/actuator/health")
                        .retrieve()
                        .body(String.class))
                .isInstanceOf(RestClientException.class);
    }

    @Test
    void theSessionCookieIsSecureWhenTheBrowserUsedHttps() {
        assertThat(sessionCookie("https")).contains("; Secure");
        // HTTPS between the services, plain HTTP at the edge: a Secure cookie would never come back
        assertThat(sessionCookie("http")).doesNotContain("Secure");
    }

    private String sessionCookie(String browserProtocol) {
        ResponseEntity<String> signIn = clients.forUrl("https://localhost:" + port)
                .post()
                .uri("/api/auth/login")
                .header("X-Forwarded-Proto", browserProtocol)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("username", "admin", "password", "test-only-tls-Admin-1"))
                .retrieve()
                .toEntity(String.class);
        assertThat(signIn.getStatusCode().value()).isEqualTo(200);
        return signIn.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
    }
}
