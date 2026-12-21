package com.datamine.common.security;

import com.datamine.common.web.ProblemWriter;
import com.datamine.keys.MetricsToken;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Guards the metrics for Prometheus ({@value MetricsToken#PATH}): only with the metrics token, and not at all when
 * none is set. The security rules let the path through without a user token; this filter decides.
 */
public class MetricsTokenFilter extends OncePerRequestFilter {

    private final MetricsToken token;
    private final ProblemWriter problems;

    public MetricsTokenFilter(MetricsToken token, ProblemWriter problems) {
        this.token = token;
        this.problems = problems;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals(MetricsToken.PATH) && !path.startsWith(MetricsToken.PATH + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!token.configured()) {
            problems.write(request, response, HttpStatus.NOT_FOUND, MetricsToken.off());
            return;
        }
        if (!token.accepts(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"metrics\"");
            problems.write(request, response, HttpStatus.UNAUTHORIZED, MetricsToken.refusal());
            return;
        }
        chain.doFilter(request, response);
    }
}
