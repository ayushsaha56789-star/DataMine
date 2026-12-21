package com.datamine.keys;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The log format and where traces go, read before the service starts so that a mistake stops it at once.
 *
 * <ul>
 *   <li>{@code DATAMINE_LOG_FORMAT}: {@code text} (the default, a line of text per event with the trace id) or
 *       {@code json}, a JSON object per line for a log collector (Elastic Common Schema, with {@code traceId} and
 *       {@code spanId}); {@code logstash} and {@code gelf} pick those JSON shapes instead.
 *   <li>{@code DATAMINE_OTLP_ENDPOINT}: an OpenTelemetry collector that takes OTLP over HTTP, such as Jaeger
 *       ({@code http://jaeger:4318}; {@code /v1/traces} is added to an address without a path). Without one the
 *       traces are not sent anywhere, but every request still has its trace id. Spring Boot would build an exporter
 *       for an empty address too, so the property is set only when there is one.
 * </ul>
 */
public class ObservabilityEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String LOG_FORMAT = "DATAMINE_LOG_FORMAT";
    static final String OTLP_ENDPOINT = "DATAMINE_OTLP_ENDPOINT";
    static final String STRUCTURED = "logging.structured.format.console";
    static final String TRACES = "management.opentelemetry.tracing.export.otlp.endpoint";

    private static final Map<String, String> FORMATS =
            Map.of("json", "ecs", "ecs", "ecs", "logstash", "logstash", "gelf", "gelf");

    @Override
    public int getOrder() {
        return SecretsEnvironmentPostProcessor.ORDER - 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> published = new LinkedHashMap<>();
        String structured = structured(environment.getProperty(LOG_FORMAT));
        if (structured != null) published.put(STRUCTURED, structured);
        String traces = traces(environment.getProperty(OTLP_ENDPOINT));
        if (traces != null) published.put(TRACES, traces);
        if (!published.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("datamineObservability", published));
        }
    }

    /** The structured format for this setting, or null for text. */
    static String structured(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty() || v.equals("text")) return null;
        String format = FORMATS.get(v);
        if (format == null) {
            throw new SecretException(
                    LOG_FORMAT + " is '" + value.trim() + "', which is not a log format.",
                    "Set it to text (the default) or json; logstash and gelf are other JSON shapes.");
        }
        return format;
    }

    /** The address traces are sent to, or null for none. */
    static String traces(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return null;
        URI uri;
        try {
            uri = new URI(v);
        } catch (URISyntaxException e) {
            uri = null;
        }
        String scheme =
                uri == null || uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri == null || uri.getHost() == null || !(scheme.equals("http") || scheme.equals("https"))) {
            throw new SecretException(
                    OTLP_ENDPOINT + " is '" + v + "', which is not the http:// or https:// address of an OTLP"
                            + " collector.",
                    "Set the address where the collector takes OTLP over HTTP, such as http://jaeger:4318 (Jaeger) or"
                            + " http://localhost:4318, or remove it.");
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.isEmpty() || path.equals("/")) return v.replaceAll("/+$", "") + "/v1/traces";
        return v;
    }
}
