package com.horus.bap.commons.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Turns every failure into application/problem+json. A 500 never carries a stack trace, class name or SQL (AP-10). */
@RestControllerAdvice
public class ProblemAdvice {

    private static final Logger LOG = LoggerFactory.getLogger(ProblemAdvice.class);

    @ExceptionHandler(ProblemException.class)
    public ResponseEntity<ProblemBody> problem(ProblemException e, HttpServletRequest request) {
        return respond(ProblemBody.of(e.status(), e.code(), e.title(), e.getMessage(), request.getRequestURI(), e.violations()), e.status());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemBody> missingHeader(MissingRequestHeaderException e, HttpServletRequest request) {
        List<ProblemBody.Violation> v = List.of(new ProblemBody.Violation(e.getHeaderName(), "REQUIRED", "Header is required"));
        return respond(ProblemBody.of(422, "VALIDATION_FAILED", "Validation failed", "Header " + e.getHeaderName() + " is required",
                request.getRequestURI(), v), 422);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemBody> malformed(Exception e, HttpServletRequest request) {
        return respond(ProblemBody.of(400, "MALFORMED_REQUEST", "Malformed request", "The request could not be read.",
                request.getRequestURI(), null), 400);
    }

    /** A required query parameter that is missing is the caller's mistake: 400, never 500 (#325). */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ProblemBody> missingParameter(MissingServletRequestParameterException e, HttpServletRequest request) {
        List<ProblemBody.Violation> v = List.of(new ProblemBody.Violation(e.getParameterName(), "REQUIRED", "Query parameter is required"));
        return respond(ProblemBody.of(400, "VALIDATION_FAILED", "Validation failed", "Query parameter " + e.getParameterName() + " is required",
                request.getRequestURI(), v), 400);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemBody> noResource(NoResourceFoundException e, HttpServletRequest request) {
        return respond(ProblemBody.of(404, "NOT_FOUND", "Not found", "No such resource.", request.getRequestURI(), null), 404);
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    ResponseEntity<ProblemBody> denied(Exception e, HttpServletRequest request) {
        return respond(ProblemBody.of(403, "FORBIDDEN", "Forbidden", "The token does not allow this operation.", request.getRequestURI(), null), 403);
    }

    @ExceptionHandler(org.springframework.security.core.AuthenticationException.class)
    ResponseEntity<ProblemBody> unauthenticated(Exception e, HttpServletRequest request) {
        return respond(ProblemBody.of(401, "UNAUTHENTICATED", "Unauthorised", "A valid token is required.", request.getRequestURI(), null), 401);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemBody> unexpected(Exception e, HttpServletRequest request) {
        LOG.error("unhandled failure on {}", request.getRequestURI(), e);
        return respond(ProblemBody.of(500, "INTERNAL_ERROR", "Internal error", "Something went wrong. Quote the correlation id.",
                request.getRequestURI(), null), 500);
    }

    static ResponseEntity<ProblemBody> respond(ProblemBody body, int status) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
