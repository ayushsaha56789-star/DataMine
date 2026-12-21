package com.datamine.common.web;

import com.datamine.common.observability.TraceIds;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Turns every failure into an RFC 7807 problem detail. Validation failures carry
 * {@code errors: {field: message}} so the UI can mark the fields. Every problem carries {@code type} and
 * {@code instance} (Spring 7 leaves them empty by default).
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final URI ABOUT_BLANK = URI.create("about:blank");

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApi(ApiException ex, HttpServletRequest request) {
        ProblemDetail body = ex.errors().isEmpty()
                ? problem(ex.status(), ex.getMessage(), request.getRequestURI())
                : validationProblem(ex.errors(), request.getRequestURI());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(body.getStatus());
        if (ex.retryAfter() != null) {
            // whole seconds, rounded up: a client that waits this long is let in
            long seconds = Math.max(1, (ex.retryAfter().toMillis() + 999) / 1000);
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
            body.setProperty("retryAfterSeconds", seconds);
        }
        return response.body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex, HttpServletRequest request) {
        return problem(
                HttpStatus.FORBIDDEN, "You do not have permission to perform this action", request.getRequestURI());
    }

    @ExceptionHandler(AuthenticationException.class)
    public ProblemDetail handleAuthentication(AuthenticationException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, "Please sign in again", request.getRequestURI());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex, HttpServletRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getConstraintViolations()
                .forEach(v -> errors.putIfAbsent(lastNode(v.getPropertyPath().toString()), v.getMessage()));
        return validationProblem(errors, request.getRequestURI());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        log.warn("Data integrity violation: {}", ex.getMostSpecificCause().getMessage());
        return problem(HttpStatus.CONFLICT, "The change conflicts with existing data", request.getRequestURI());
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex, HttpServletRequest request) {
        // the trace id: in the answer (traceId) and in each log line of this request, so the log finds the details
        String trace = TraceIds.current();
        String reference = trace != null ? trace : UUID.randomUUID().toString().substring(0, 8);
        log.error("Unexpected error (reference {})", reference, ex);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Something went wrong on the server (reference " + reference + "). Details are in the service log.",
                request.getRequestURI());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        ex.getBindingResult()
                .getGlobalErrors()
                .forEach(e -> errors.putIfAbsent(e.getObjectName(), e.getDefaultMessage()));
        return ResponseEntity.badRequest().headers(headers).body(validationProblem(errors, path(request)));
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(result -> {
            String name = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(e -> errors.putIfAbsent(name, e.getDefaultMessage()));
        });
        return ResponseEntity.badRequest().headers(headers).body(validationProblem(errors, path(request)));
    }

    /** Spring's own handlers (bad JSON, unknown path, wrong method, ...) get the same type/instance fields. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            complete(problem, path(request));
        }
        return response;
    }

    private static ProblemDetail problem(HttpStatusCode status, String detail, String path) {
        return complete(ProblemDetail.forStatusAndDetail(status, detail), path);
    }

    private static ProblemDetail complete(ProblemDetail problem, String path) {
        if (problem.getType() == null) problem.setType(ABOUT_BLANK);
        String trace = TraceIds.current();
        if (trace != null) problem.setProperty(TraceIds.PROPERTY, trace);
        if (problem.getInstance() == null && path != null) {
            try {
                problem.setInstance(URI.create(path));
            } catch (IllegalArgumentException ignored) {
                // leave instance empty for paths that are not valid URIs
            }
        }
        return problem;
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet
                ? servlet.getRequest().getRequestURI()
                : null;
    }

    private static ProblemDetail validationProblem(Map<String, String> errors, String path) {
        String detail;
        if (errors.isEmpty()) {
            detail = "The request is not valid";
        } else {
            Map.Entry<String, String> first = errors.entrySet().iterator().next();
            detail = first.getKey() + ": " + first.getValue()
                    + (errors.size() > 1 ? " (and " + (errors.size() - 1) + " more)" : "");
        }
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, detail, path);
        problem.setProperty("errors", errors);
        return problem;
    }

    private static String lastNode(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }
}
