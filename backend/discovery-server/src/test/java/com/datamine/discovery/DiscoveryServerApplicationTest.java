package com.datamine.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "datamine.metrics.token=" + DiscoveryServerApplicationTest.METRICS_TOKEN)
class DiscoveryServerApplicationTest {

    static final String METRICS_TOKEN = "test-only-metrics-token-0123456789";

    @LocalServerPort
    int port;

    @Test
    void theRegistrysMetricsNeedTheMetricsToken() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        URI uri = URI.create("http://localhost:" + port + "/actuator/prometheus");
        HttpResponse<String> none =
                http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(none.statusCode()).isEqualTo(401);
        assertThat(none.body()).contains("DATAMINE_METRICS_TOKEN");
        HttpResponse<String> wrong = http.send(
                HttpRequest.newBuilder(uri)
                        .header("Authorization", "Bearer not-" + METRICS_TOKEN)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(wrong.statusCode()).isEqualTo(401);
        HttpResponse<String> scrape = http.send(
                HttpRequest.newBuilder(uri)
                        .header("Authorization", "Bearer " + METRICS_TOKEN)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains("application=\"discovery-server\"").contains("jvm_memory_used_bytes");
        // the health check stays open
        assertThat(http.send(
                                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(200);
    }
}
