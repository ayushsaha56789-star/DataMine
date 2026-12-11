package com.datamine.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.schema.ApiClient.Response;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;

/** connection-service is not running: planning answers 503 with a readable reason. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:schema-down-test;DB_CLOSE_DELAY=-1",
            "datamine.audit.enabled=false",
            "datamine.schema.connection-service-url=http://127.0.0.1:1"
        })
class ConnectionServiceDownTest {

    @LocalServerPort
    int port;

    @Test
    void planningExplainsThatConnectionServiceIsDown() {
        Response r = new ApiClient(port)
                .call(HttpMethod.POST, "/api/schema/plan", SchemaApiTest.sync("a", "b"), ApiClient.admin());
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.detail())
                .startsWith("connection-service is not running or not reachable")
                .doesNotContain("null");
    }
}
