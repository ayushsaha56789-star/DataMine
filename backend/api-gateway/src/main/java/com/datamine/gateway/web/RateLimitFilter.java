package com.datamine.gateway.web;

import com.datamine.gateway.config.Problems;

import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;

/**
 * Limits how often one client may call the API: signing in per address ({@code datamine.gateway.sign-in-limit} a
 * minute), and everything else per signed-in user, or per address before signing in
 * ({@code datamine.gateway.request-limit}). Over a limit the answer is 429 with Retry-After, before any service is
 * asked. It runs after the security checks, which know the user; a request they refuse never counts.
 */
public class RateLimitFilter implements WebFilter, Ordered {

    static final String SIGN_IN_PATH = "/api/auth/login";

    private final RequestLimit signIns;
    private final RequestLimit requests;
    private final Problems problems;

    public RateLimitFilter(int signInLimit, int requestLimit, Problems problems) {
        this.signIns = new RequestLimit(signInLimit, System::nanoTime);
        this.requests = new RequestLimit(requestLimit, System::nanoTime);
        this.problems = problems;
    }

    /** After Spring Security's filters (at -100). */
    @Override
    public int getOrder() {
        return 0;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().pathWithinApplication().value();
        if (!path.startsWith("/api/") || HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        String address = ClientAddress.of(exchange);
        if (HttpMethod.POST.equals(request.getMethod()) && SIGN_IN_PATH.equals(path)) {
            return pass(signIns, address, "Too many sign-in attempts from your address", exchange, chain);
        }
        if (requests.isOff()) return chain.filter(exchange);
        return exchange.getPrincipal()
                .map(user -> "user " + user.getName())
                .defaultIfEmpty("address " + address)
                .flatMap(key -> pass(requests, key, "Too many requests", exchange, chain));
    }

    private Mono<Void> pass(
            RequestLimit limit, String key, String what, ServerWebExchange exchange, WebFilterChain chain) {
        Duration wait = limit.take(key);
        if (wait.isZero()) return chain.filter(exchange);
        long seconds = Math.max(1, (wait.toMillis() + 999) / 1000);
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
        return problems.write(
                exchange,
                HttpStatus.TOO_MANY_REQUESTS,
                what + ". Wait " + seconds + (seconds == 1 ? " second" : " seconds") + " before trying again.",
                Map.of("retryAfterSeconds", seconds));
    }
}
