package com.datamine.gateway.web;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.handler.TracingObservationHandler;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Optional;

/**
 * The trace id of a request through the gateway: the id the services get with the request (W3C
 * {@code traceparent}), in every log line about it, in the gateway's error answers and in the {@value #HEADER} header
 * of every answer, so the UI can show it as an error's reference. Before any other filter, so that refused requests
 * carry it too.
 */
public class GatewayTraces implements WebFilter, org.springframework.core.Ordered {

    public static final String HEADER = "X-Trace-Id";
    public static final String PROPERTY = "traceId";

    @Override
    public int getOrder() {
        return HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getResponse().beforeCommit(() -> {
            id(exchange).ifPresent(id -> exchange.getResponse().getHeaders().set(HEADER, id));
            return Mono.empty();
        });
        return chain.filter(exchange);
    }

    /** The request's trace id, when it has one. */
    public static Optional<String> id(ServerWebExchange exchange) {
        return ServerRequestObservationContext.findCurrent(exchange.getAttributes())
                .map(context -> {
                    TracingObservationHandler.TracingContext tracing =
                            context.get(TracingObservationHandler.TracingContext.class);
                    return tracing == null ? null : tracing.getSpan();
                })
                .map(Span::context)
                .map(context -> context.traceId())
                .filter(id -> !id.isBlank() && !id.chars().allMatch(c -> c == '0'));
    }
}
