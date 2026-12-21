package com.datamine.gateway.web;

import com.datamine.gateway.config.Problems;
import com.datamine.keys.MetricsToken;

import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * The gateway's metrics for Prometheus ({@value MetricsToken#PATH}): only with the metrics token, and not at all
 * without one. Before Spring Security's filters (at -100), which let the path through without a sign-in token.
 */
public class MetricsTokenWebFilter implements WebFilter, Ordered {

    private final MetricsToken token;
    private final Problems problems;

    public MetricsTokenWebFilter(MetricsToken token, Problems problems) {
        this.token = token;
        this.problems = problems;
    }

    @Override
    public int getOrder() {
        return -200;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (!path.equals(MetricsToken.PATH) && !path.startsWith(MetricsToken.PATH + "/")) {
            return chain.filter(exchange);
        }
        if (!token.configured()) return problems.write(exchange, HttpStatus.NOT_FOUND, MetricsToken.off());
        if (!token.accepts(exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION))) {
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"metrics\"");
            return problems.write(exchange, HttpStatus.UNAUTHORIZED, MetricsToken.refusal());
        }
        return chain.filter(exchange);
    }
}
