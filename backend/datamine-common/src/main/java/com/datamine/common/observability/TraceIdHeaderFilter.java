package com.datamine.common.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Gives every answer the request's trace id ({@value TraceIds#HEADER}). Runs inside the request's observation. */
public class TraceIdHeaderFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = TraceIds.current();
        if (id != null) response.setHeader(TraceIds.HEADER, id);
        chain.doFilter(request, response);
    }
}
