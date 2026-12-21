package com.datamine.discovery;

import com.datamine.keys.MetricsToken;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The registry's metrics for Prometheus, like the services': only with the metrics token, and not without one. */
@Configuration(proxyBeanMethods = false)
class MetricsAccess {

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> metricsTokenFilter(
            @Value("${" + MetricsToken.PROPERTY + ":}") String configured) {
        MetricsToken token = MetricsToken.of(configured);
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if (!token.configured()) {
                    refuse(response, HttpStatus.NOT_FOUND, MetricsToken.off());
                } else if (!token.accepts(request.getHeader(HttpHeaders.AUTHORIZATION))) {
                    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"metrics\"");
                    refuse(response, HttpStatus.UNAUTHORIZED, MetricsToken.refusal());
                } else {
                    chain.doFilter(request, response);
                }
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(MetricsToken.PATH, MetricsToken.PATH + "/*");
        return registration;
    }

    private static void refuse(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        String json = "{\"title\":\"" + status.getReasonPhrase() + "\",\"status\":" + status.value() + ",\"detail\":\""
                + detail.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }
}
