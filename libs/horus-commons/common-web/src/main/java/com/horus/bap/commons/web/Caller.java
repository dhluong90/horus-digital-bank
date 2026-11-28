package com.horus.bap.commons.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The authenticated caller. The tenant and the customer come from the validated token only, never from a request
 * body, path, query or header (AP-17).
 */
public record Caller(String tenantId, String customerId, String subject, String token) {

    public static final String TENANT_CLAIM = "tenant_id";
    public static final String CUSTOMER_CLAIM = "customer_id";

    /** A service that holds this scope may name the customer it acts for in {@code X-Customer-Id} and {@code X-Tenant-Id}. */
    public static final String ON_BEHALF_AUTHORITY = "SCOPE_svc:on-behalf";

    public static Caller current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            boolean onBehalf = auth.getAuthorities().stream().anyMatch(a -> ON_BEHALF_AUTHORITY.equals(a.getAuthority()));
            if (onBehalf && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                return from(jwtAuth.getToken(), attrs.getRequest().getHeader(ServiceTokenProvider.TENANT_HEADER),
                        attrs.getRequest().getHeader(ServiceTokenProvider.CUSTOMER_HEADER));
            }
            return from(jwtAuth.getToken());
        }
        throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("no token");
    }

    public static Caller from(Jwt jwt) {
        return from(jwt, null, null);
    }

    /**
     * The caller of a verified service token that acts for a customer. The headers are read only after the token was
     * validated and found to hold {@code svc:on-behalf}; a customer token never reaches here with headers.
     */
    static Caller from(Jwt jwt, String tenantHeader, String customerHeader) {
        String tenant = tenantHeader != null && !tenantHeader.isBlank() ? tenantHeader : jwt.getClaimAsString(TENANT_CLAIM);
        if (tenant == null || tenant.isBlank()) {
            throw new ProblemException(403, "TENANT_MISSING", "Forbidden", "The token carries no tenant.");
        }
        String customer = customerHeader != null && !customerHeader.isBlank() ? customerHeader : jwt.getClaimAsString(CUSTOMER_CLAIM);
        return new Caller(tenant, customer, jwt.getSubject(), jwt.getTokenValue());
    }

    /** The customer id, required for operations done on a customer's behalf. */
    public String requireCustomer() {
        if (customerId == null || customerId.isBlank()) {
            throw new ProblemException(403, "CUSTOMER_MISSING", "Forbidden", "The token is not a customer token.");
        }
        return customerId;
    }
}
