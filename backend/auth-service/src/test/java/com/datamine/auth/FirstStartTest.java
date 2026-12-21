package com.datamine.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/** A new installation whose installer left the first administrator's password at the built-in one. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:first-start-test;DB_CLOSE_DELAY=-1",
            // an empty DATAMINE_ADMIN_PASSWORD, which is as good as none (and wins over the test run's environment)
            "datamine.auth.admin-password="
        })
class FirstStartTest {

    record Response(int status, JsonNode body) {}

    @LocalServerPort
    int port;

    @Test
    void theFirstAdministratorMustReplaceTheBuiltInPassword(CapturedOutput output) {
        assertThat(output).contains("Created the first user 'admin' with the built-in password: it must be changed");

        Response first =
                call(HttpMethod.POST, "/api/auth/login", Map.of("username", "admin", "password", "Admin@123"), null);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.body().get("user").get("mustChangePassword").asBoolean())
                .isTrue();
        String token = first.body().get("accessToken").asString();
        assertThat(call(HttpMethod.GET, "/api/users", null, token).status()).isEqualTo(403);

        Response changed = call(
                HttpMethod.POST,
                "/api/auth/change-password",
                Map.of("currentPassword", "Admin@123", "newPassword", "test-only-Admin-own-1"),
                token);
        assertThat(changed.status()).isEqualTo(204);

        assertThat(call(HttpMethod.POST, "/api/auth/login", Map.of("username", "admin", "password", "Admin@123"), null)
                        .status())
                .isEqualTo(401);
        Response own = call(
                HttpMethod.POST,
                "/api/auth/login",
                Map.of("username", "admin", "password", "test-only-Admin-own-1"),
                null);
        assertThat(own.body().get("user").get("mustChangePassword").asBoolean()).isFalse();
        assertThat(call(
                                HttpMethod.GET,
                                "/api/users",
                                null,
                                own.body().get("accessToken").asString())
                        .status())
                .isEqualTo(200);
    }

    private Response call(HttpMethod method, String path, Object body, String token) {
        RestClient.RequestBodySpec spec =
                RestClient.create("http://localhost:" + port).method(method).uri(path);
        if (token != null) spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        return spec.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            return new Response(
                    res.getStatusCode().value(),
                    bytes.length == 0 ? null : JsonMapper.builder().build().readTree(bytes));
        });
    }
}
