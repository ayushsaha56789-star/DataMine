package com.datamine.gateway.web;

import com.datamine.gateway.config.GatewayProperties;
import com.datamine.gateway.config.InternalHttp;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code GET /api/system/health} (SYSTEM_MONITOR): every DataMine service with the instances registered in Eureka
 * and the status each instance reports on {@code /actuator/health}. A service without instances is DOWN.
 */
@RestController
public class SystemHealthController {

    public record InstanceHealth(String instanceId, String host, int port, String status, String uri) {}

    public record ServiceHealth(String name, String status, List<InstanceHealth> instances) {}

    public record SystemHealth(String status, Instant checkedAt, List<ServiceHealth> services) {}

    private static final Set<String> KNOWN = Set.of("UP", "DOWN", "OUT_OF_SERVICE", "UNKNOWN");
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);
    private static final String DISCOVERY = "discovery-server";
    private static final String GATEWAY = "api-gateway";

    private final ReactiveDiscoveryClient discovery;
    private final GatewayProperties properties;
    private final URI discoveryUri;
    private final String ownHost;
    private final int ownPort;
    private final WebClient http;
    /** The service registry answers plain HTTP: it carries no credentials. */
    private final WebClient registry;

    private final String ownScheme;

    public SystemHealthController(
            ReactiveDiscoveryClient discovery,
            GatewayProperties properties,
            @Value("${eureka.client.service-url.defaultZone}") String eurekaZone,
            @Value("${eureka.instance.hostname:localhost}") String ownHost,
            @Value("${server.port:8080}") int ownPort,
            InternalHttp internalHttp) {
        this.discovery = discovery;
        this.properties = properties;
        this.discoveryUri = URI.create(eurekaZone.replaceAll("/eureka/?$", ""));
        this.ownHost = ownHost;
        this.ownPort = ownPort;
        this.http = internalHttp.client(Duration.ofSeconds(2), PROBE_TIMEOUT);
        this.registry = InternalHttp.plain().client(Duration.ofSeconds(2), PROBE_TIMEOUT);
        this.ownScheme = internalHttp.secure() ? "https" : "http";
    }

    @GetMapping("/api/system/health")
    public Mono<SystemHealth> health() {
        return Flux.fromIterable(properties.services())
                .flatMapSequential(this::service)
                .collectList()
                .map(services -> new SystemHealth(
                        services.stream().allMatch(s -> s.status().equals("UP")) ? "UP" : "DOWN",
                        Instant.now(),
                        services));
    }

    private Mono<ServiceHealth> service(String name) {
        if (name.equals(GATEWAY)) {
            String uri = ownScheme + "://" + ownHost + ":" + ownPort;
            return Mono.just(new ServiceHealth(
                    name,
                    "UP",
                    List.of(new InstanceHealth(ownHost + ":" + name + ":" + ownPort, ownHost, ownPort, "UP", uri))));
        }
        if (name.equals(DISCOVERY)) {
            int port = discoveryUri.getPort() < 0 ? 80 : discoveryUri.getPort();
            return probe(registry, discoveryUri.toString())
                    .map(status -> new ServiceHealth(
                            name,
                            status,
                            List.of(new InstanceHealth(
                                    discoveryUri.getHost() + ":" + name + ":" + port,
                                    discoveryUri.getHost(),
                                    port,
                                    status,
                                    discoveryUri.toString()))));
        }
        return discovery
                .getInstances(name)
                .flatMap(this::instance)
                .collectList()
                .onErrorReturn(List.of())
                .map(instances -> new ServiceHealth(
                        name, instances.stream().anyMatch(i -> i.status().equals("UP")) ? "UP" : "DOWN", instances));
    }

    private Mono<InstanceHealth> instance(ServiceInstance instance) {
        String uri = instance.getUri().toString();
        return probe(http, uri)
                .map(status -> new InstanceHealth(
                        instance.getInstanceId(), instance.getHost(), instance.getPort(), status, uri));
    }

    /** Status reported by {@code /actuator/health}; DOWN when the instance does not answer in time. */
    private Mono<String> probe(WebClient client, String baseUri) {
        return client.get()
                .uri(baseUri + "/actuator/health")
                .exchangeToMono(response -> response.bodyToMono(Map.class).defaultIfEmpty(Map.of()))
                .map(body -> {
                    Object status = body.get("status");
                    String s = status == null ? "UNKNOWN" : status.toString();
                    return KNOWN.contains(s) ? s : "UNKNOWN";
                })
                .timeout(PROBE_TIMEOUT)
                .onErrorReturn("DOWN");
    }
}
