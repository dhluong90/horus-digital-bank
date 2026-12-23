package com.horus.bap.commons.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import tools.jackson.databind.ObjectMapper;

/**
 * Answers a failed authentication with a fixed text: 401 for a bad or missing token, 503 when the identity provider could not
 * be reached (#132). The reason is never in the body.
 */
public final class TokenAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper json;
    private final AuthenticationEntryPoint onUnauthenticated;

    public TokenAuthenticationEntryPoint(ObjectMapper json) {
        this(json, null);
    }

    /** @param onUnauthenticated answers the 401 case when a host has its own problem format; null for the default body */
    public TokenAuthenticationEntryPoint(ObjectMapper json, AuthenticationEntryPoint onUnauthenticated) {
        this.json = json;
        this.onUnauthenticated = onUnauthenticated;
    }

    @Override
    public void commence(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex)
            throws IOException, jakarta.servlet.ServletException {
        if (ex instanceof AuthenticationServiceException) {
            write(res, 503, "IDENTITY_UNAVAILABLE", "Service unavailable", "Sign-in cannot be checked right now. Try again shortly.",
                    req.getRequestURI());
            res.setHeader("Retry-After", "5");
        } else if (onUnauthenticated != null) {
            onUnauthenticated.commence(req, res, ex);
        } else {
            write(res, 401, "UNAUTHENTICATED", "Unauthorised", "A valid token is required.", req.getRequestURI());
        }
    }

    private void write(HttpServletResponse res, int status, String code, String title, String detail, String instance) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getOutputStream().write(json.writeValueAsBytes(ProblemBody.of(status, code, title, detail, instance, null)));
    }
}
