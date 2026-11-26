package com.horus.bap.commons.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The authenticated caller. The tenant and the customer come from the validated token only, never from a request
 * body, path, query or header (AP-17).
 */
public record Caller(String tenantId, String customerId, String subject, String token) {

    public static final String TENANT_CLAIM = "tenant_id";
    public static final String CUSTOMER_CLAIM = "customer_id";

    public static Caller current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            return from(jwtAuth.getToken());
        }
        throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("no token");
    }

    public static Caller from(Jwt jwt) {
        String tenant = jwt.getClaimAsString(TENANT_CLAIM);
        if (tenant == null || tenant.isBlank()) {
            throw new ProblemException(403, "TENANT_MISSING", "Forbidden", "The token carries no tenant.");
        }
        return new Caller(tenant, jwt.getClaimAsString(CUSTOMER_CLAIM), jwt.getSubject(), jwt.getTokenValue());
    }

    /** The customer id, required for operations done on a customer's behalf. */
    public String requireCustomer() {
        if (customerId == null || customerId.isBlank()) {
            throw new ProblemException(403, "CUSTOMER_MISSING", "Forbidden", "The token is not a customer token.");
        }
        return customerId;
    }
}
