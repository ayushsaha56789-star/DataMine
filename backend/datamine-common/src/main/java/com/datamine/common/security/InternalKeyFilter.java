package com.datamine.common.security;

import com.datamine.common.web.ProblemWriter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Guards {@code /internal/**}: service-to-service endpoints the gateway never routes. Callers must send the shared
 * key in {@value #HEADER}. Whether a user token is needed as well is decided by the normal security rules.
 */
public class InternalKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Internal-Key";
    public static final String PATH_PREFIX = "/internal/";

    private final byte[] expected;
    private final ProblemWriter problems;

    public InternalKeyFilter(String internalKey, ProblemWriter problems) {
        this.expected = internalKey == null ? new byte[0] : internalKey.getBytes(StandardCharsets.UTF_8);
        this.problems = problems;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith(PATH_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        boolean valid = expected.length > 0
                && provided != null
                && MessageDigest.isEqual(expected, provided.getBytes(StandardCharsets.UTF_8));
        if (!valid) {
            problems.write(request, response, HttpStatus.FORBIDDEN, "This endpoint is only for DataMine services");
            return;
        }
        chain.doFilter(request, response);
    }
}
