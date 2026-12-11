package com.datamine.gateway.web;

import com.datamine.gateway.config.Problems;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;

/**
 * Gateway failures as problem details with a message a user can act on, e.g. "connection-service is not running"
 * instead of a bare 503.
 */
@Component
@Order(-2)
public class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final Problems problems;

    public GatewayErrorHandler(Problems problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        String service = serviceName(exchange);
        if (ex instanceof NotFoundException) {
            return problems.write(
                    exchange,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    service + " is not running or not registered yet. Start it, wait a few seconds and try again.");
        }
        if (hasCause(ex, ConnectException.class)) {
            return problems.write(
                    exchange, HttpStatus.BAD_GATEWAY, service + " did not accept the connection. Is it still running?");
        }
        if (hasCause(ex, TimeoutException.class)) {
            return problems.write(exchange, HttpStatus.GATEWAY_TIMEOUT, service + " did not answer in time");
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode code = rse.getStatusCode();
            HttpStatus status = HttpStatus.resolve(code.value());
            if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
            String detail = status == HttpStatus.NOT_FOUND
                    ? "There is no API endpoint at "
                            + exchange.getRequest().getPath().value()
                    : rse.getReason() != null ? rse.getReason() : status.getReasonPhrase();
            return problems.write(exchange, status, detail);
        }
        log.error("Gateway error on {}", exchange.getRequest().getPath().value(), ex);
        return problems.write(
                exchange, HttpStatus.INTERNAL_SERVER_ERROR, "The API gateway could not handle the request");
    }

    private static String serviceName(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route == null ? "The service" : route.getId();
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) return true;
        }
        return false;
    }
}
