package com.horus.bap.commons.web;

import java.util.Collection;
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
    public static final String ALLOWED_TENANTS_CLAIM = "allowed_tenants";

    /** A service that holds this scope may name the customer it acts for in {@code X-Customer-Id} and {@code X-Tenant-Id}. */
    public static final String ON_BEHALF_AUTHORITY = "SCOPE_svc:on-behalf";

    public static Caller current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            boolean onBehalf = auth.getAuthorities().stream().anyMatch(a -> ON_BEHALF_AUTHORITY.equals(a.getAuthority()));
            String tenantHeader = null;
            String customerHeader = null;
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                tenantHeader = attrs.getRequest().getHeader(ServiceTokenProvider.TENANT_HEADER);
                customerHeader = attrs.getRequest().getHeader(ServiceTokenProvider.CUSTOMER_HEADER);
            }
            return from(jwtAuth.getToken(), tenantHeader, onBehalf ? customerHeader : null, onBehalf);
        }
        throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("no token");
    }

    public static Caller from(Jwt jwt) {
        return from(jwt, null, null, false);
    }

    static Caller from(Jwt jwt, String tenantHeader, String customerHeader) {
        return from(jwt, tenantHeader, customerHeader, true);
    }

    /**
     * Resolves the caller from a verified JWT. When {@code X-Tenant-Id} is present, checks that the calling identity may
     * act for that tenant (via {@code allowed_tenants} or {@code tenant_id}, supporting {@code *}) and rejects any
     * mismatch with HTTP 403 ({@code TENANT_FORBIDDEN}).
     */
    static Caller from(Jwt jwt, String tenantHeader, String customerHeader, boolean onBehalf) {
        String tokenTenant = jwt.getClaimAsString(TENANT_CLAIM);
        String tenant;
        if (tenantHeader != null && !tenantHeader.isBlank()) {
            boolean allowed = onBehalf ? isAllowedTenant(jwt, tokenTenant, tenantHeader) : tenantHeader.equals(tokenTenant);
            if (!allowed) {
                throw new ProblemException(403, "TENANT_FORBIDDEN", "Forbidden",
                        "The calling service may not act for tenant " + tenantHeader + ".");
            }
            tenant = onBehalf ? tenantHeader : tokenTenant;
        } else {
            tenant = tokenTenant;
        }
        if (tenant == null || tenant.isBlank()) {
            throw new ProblemException(403, "TENANT_MISSING", "Forbidden", "The token carries no tenant.");
        }
        String customer = onBehalf && customerHeader != null && !customerHeader.isBlank()
                ? customerHeader
                : jwt.getClaimAsString(CUSTOMER_CLAIM);
        return new Caller(tenant, customer, jwt.getSubject(), jwt.getTokenValue());
    }

    private static boolean isAllowedTenant(Jwt jwt, String tokenTenant, String requestedTenant) {
        Object claim = jwt.getClaim(ALLOWED_TENANTS_CLAIM);
        if (claim instanceof Collection<?> entries) {
            return entries.stream().map(Object::toString).anyMatch(t -> "*".equals(t) || requestedTenant.equals(t));
        }
        if (claim instanceof String single && !single.isBlank()) {
            return "*".equals(single) || requestedTenant.equals(single);
        }
        return tokenTenant != null && ("*".equals(tokenTenant) || requestedTenant.equals(tokenTenant));
    }

    /** The customer id, required for operations done on a customer's behalf. */
    public String requireCustomer() {
        if (customerId == null || customerId.isBlank()) {
            throw new ProblemException(403, "CUSTOMER_MISSING", "Forbidden", "The token is not a customer token.");
        }
        return customerId;
    }
}
