package com.datamine.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** The metrics token, the log format and where traces go: what each setting becomes, and what stops the start. */
class ObservabilityTest {

    private static final String TOKEN = "test-only-metrics-token-0123456789";

    @Test
    void theMetricsTokenIsCheckedAsABearerTokenAndOnlyWhenSet() {
        MetricsToken none = MetricsToken.of("  ");
        assertThat(none.configured()).isFalse();
        assertThat(none.accepts("Bearer ")).isFalse();
        assertThat(none.accepts(null)).isFalse();

        MetricsToken token = MetricsToken.of(" " + TOKEN + " ");
        assertThat(token.configured()).isTrue();
        assertThat(token.accepts("Bearer " + TOKEN)).isTrue();
        assertThat(token.accepts("bearer " + TOKEN)).isTrue();
        assertThat(token.accepts("Bearer " + TOKEN + "x")).isFalse();
        assertThat(token.accepts("Bearer " + TOKEN.substring(1))).isFalse();
        assertThat(token.accepts("Basic " + TOKEN)).isFalse();
        assertThat(token.accepts(TOKEN)).isFalse();
        assertThat(token.accepts(null)).isFalse();

        assertThatThrownBy(() -> MetricsToken.of("short-token"))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining("(DATAMINE_METRICS_TOKEN) is too short")
                .satisfies(e -> assertThat(((SecretException) e).getAction()).contains("openssl rand -hex 32"));
    }

    @Test
    void theLogFormatIsTextOrOneOfTheJsonShapes() {
        assertThat(ObservabilityEnvironmentPostProcessor.structured(null)).isNull();
        assertThat(ObservabilityEnvironmentPostProcessor.structured("")).isNull();
        assertThat(ObservabilityEnvironmentPostProcessor.structured("Text")).isNull();
        assertThat(ObservabilityEnvironmentPostProcessor.structured("json")).isEqualTo("ecs");
        assertThat(ObservabilityEnvironmentPostProcessor.structured(" JSON ")).isEqualTo("ecs");
        assertThat(ObservabilityEnvironmentPostProcessor.structured("logstash")).isEqualTo("logstash");
        assertThat(ObservabilityEnvironmentPostProcessor.structured("gelf")).isEqualTo("gelf");
        assertThatThrownBy(() -> ObservabilityEnvironmentPostProcessor.structured("yaml"))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining("DATAMINE_LOG_FORMAT is 'yaml'");
    }

    @Test
    void tracesGoToAnOtlpAddressOnlyWhenOneIsSet() {
        assertThat(ObservabilityEnvironmentPostProcessor.traces(null)).isNull();
        assertThat(ObservabilityEnvironmentPostProcessor.traces(" ")).isNull();
        assertThat(ObservabilityEnvironmentPostProcessor.traces("http://jaeger:4318"))
                .isEqualTo("http://jaeger:4318/v1/traces");
        assertThat(ObservabilityEnvironmentPostProcessor.traces("http://jaeger:4318/"))
                .isEqualTo("http://jaeger:4318/v1/traces");
        assertThat(ObservabilityEnvironmentPostProcessor.traces("https://otel.example.org/v1/traces"))
                .isEqualTo("https://otel.example.org/v1/traces");
        for (String wrong : new String[] {"jaeger:4318", "ftp://jaeger:4318", "http://", "not an address"}) {
            assertThatThrownBy(() -> ObservabilityEnvironmentPostProcessor.traces(wrong))
                    .as(wrong)
                    .isInstanceOf(SecretException.class)
                    .hasMessageContaining("DATAMINE_OTLP_ENDPOINT");
        }
    }

    @Test
    void theSettingsBecomeSpringBootsProperties() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("DATAMINE_LOG_FORMAT", "json")
                .withProperty("DATAMINE_OTLP_ENDPOINT", "http://localhost:4318");
        new ObservabilityEnvironmentPostProcessor().postProcessEnvironment(environment, null);
        assertThat(environment.getProperty("logging.structured.format.console")).isEqualTo("ecs");
        assertThat(environment.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                .isEqualTo("http://localhost:4318/v1/traces");

        // nothing set: no exporter at all (Spring Boot makes one for an empty address too)
        MockEnvironment plain = new MockEnvironment();
        new ObservabilityEnvironmentPostProcessor().postProcessEnvironment(plain, null);
        assertThat(plain.containsProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                .isFalse();
        assertThat(plain.containsProperty("logging.structured.format.console")).isFalse();
    }
}
