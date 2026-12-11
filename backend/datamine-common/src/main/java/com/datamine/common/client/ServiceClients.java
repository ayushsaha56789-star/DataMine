package com.datamine.common.client;

import com.datamine.common.security.CurrentUser;
import com.datamine.common.security.InternalKeyFilter;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Builds {@link RestClient}s for calling other DataMine services by their Eureka name, e.g.
 * {@code clients.forService("connection-service").get().uri("/internal/connections/{id}", id)}.
 *
 * <p>Every request carries the shared internal key and, when there is a signed-in user, that user's token
 * (token relay), so the called service applies the same permissions.
 */
public class ServiceClients {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

    private final RestClient.Builder template;
    private final ClientHttpRequestInterceptor loadBalancer;
    private final String internalKey;

    /**
     * @param template     builder to start from (Spring Boot's, with its message converters)
     * @param loadBalancer resolves {@code http://service-name} through Eureka; null for plain URLs (tests)
     * @param internalKey  value sent in {@code X-Internal-Key}
     */
    public ServiceClients(RestClient.Builder template, ClientHttpRequestInterceptor loadBalancer, String internalKey) {
        this.template = template;
        this.loadBalancer = loadBalancer;
        this.internalKey = internalKey;
    }

    public RestClient forService(String serviceId) {
        return forBaseUrl("http://" + serviceId, loadBalancer != null);
    }

    /** A client for a fixed URL (no service discovery), with the same headers. */
    public RestClient forUrl(String baseUrl) {
        return forBaseUrl(baseUrl, false);
    }

    private RestClient forBaseUrl(String baseUrl, boolean loadBalanced) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        factory.setReadTimeout(READ_TIMEOUT);
        RestClient.Builder builder = template.clone().baseUrl(baseUrl).requestFactory(factory);
        if (loadBalanced) builder.requestInterceptor(loadBalancer);
        builder.requestInterceptor((request, body, execution) -> {
            HttpHeaders headers = request.getHeaders();
            if (internalKey != null && !internalKey.isBlank()) headers.set(InternalKeyFilter.HEADER, internalKey);
            if (!headers.containsHeader(HttpHeaders.AUTHORIZATION)) {
                CurrentUser.token().ifPresent(headers::setBearerAuth);
            }
            return execution.execute(request, body);
        });
        return builder.build();
    }
}
