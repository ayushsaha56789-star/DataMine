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
 * A token whose user must choose a new password ({@link JwtClaims#MUST_CHANGE_PASSWORD}) works only for that
 * ({@link JwtClaims#PASSWORD_CHANGE_PATHS}): every other request is refused with 403 until the password is the
 * user's own. Signing out and renewing need no token, so they work too.
 */
public class PasswordChangeFilter extends OncePerRequestFilter {

    static final String CHOOSE_FIRST =
            "Choose a new password first: until then, your sign-in works only for changing the password.";

    private final ProblemWriter problems;

    public PasswordChangeFilter(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken token
                && Boolean.TRUE.equals(token.getToken().getClaimAsBoolean(JwtClaims.MUST_CHANGE_PASSWORD))
                && !allowed(request)) {
            problems.write(request, response, HttpStatus.FORBIDDEN, CHOOSE_FIRST);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean allowed(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return JwtClaims.PASSWORD_CHANGE_PATHS.contains(request.getMethod() + " " + path);
    }
}
