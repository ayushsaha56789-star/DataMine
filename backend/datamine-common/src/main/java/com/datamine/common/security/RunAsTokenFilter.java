package com.datamine.common.security;

import com.datamine.common.web.ProblemWriter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Tokens a DataMine service got for a user ({@link JwtClaims#RUN_AS}) are for internal endpoints only: anywhere else
 * they are refused, as if there were no token. The gateway refuses them as well.
 */
public class RunAsTokenFilter extends OncePerRequestFilter {

    private final ProblemWriter problems;

    public RunAsTokenFilter(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (auth instanceof JwtAuthenticationToken token
                && token.getToken().hasClaim(JwtClaims.RUN_AS)
                && !path.startsWith(InternalKeyFilter.PATH_PREFIX)) {
            SecurityContextHolder.clearContext();
            problems.write(
                    request, response, HttpStatus.UNAUTHORIZED, "This token is only for DataMine's own services");
            return;
        }
        chain.doFilter(request, response);
    }
}
