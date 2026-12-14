package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.out.StartTokenRegister;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * Checks 4 to 7 of ADR-0011 on the start call, after the signature, issuer, expiry, audience and scope were checked by the
 * resource server. The customer and tenant come from the verified token only; a request header that disagrees is refused. A token
 * is accepted once: its jti is marked used before the payment starts. Every refusal is written to the audit first.
 */
public class StartTokenPolicy {

    /** What the token and the request say. Headers are null when absent. */
    public record Facts(String jti, String subject, String azp, String tenantId, String customerId, Instant issuedAt, Instant expiresAt,
                        String tenantHeader, String customerHeader, String deviceId) {

        public Facts(String jti, String subject, String azp, String tenantId, String customerId, Instant issuedAt, Instant expiresAt,
                     String tenantHeader, String customerHeader) {
            this(jti, subject, azp, tenantId, customerId, issuedAt, expiresAt, tenantHeader, customerHeader, null);
        }
    }

    public record Verified(String tenantId, String customerId, String deviceId) {

        public Verified(String tenantId, String customerId) {
            this(tenantId, customerId, null);
        }
    }

    /** A refusal. {@code status} is 401 for a token that cannot be trusted, 403 for a trusted token that may not do this. */
    public static class Refused extends RuntimeException {
        private final int status;
        private final String code;

        Refused(int status, String code, String reason) {
            super(reason);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    private final StartTokenRegister register;
    private final Set<String> allowedAzp;
    private final Duration maxLifetime;
    private final Duration retentionSkew;

    public StartTokenPolicy(StartTokenRegister register, Set<String> allowedAzp, Duration maxLifetime, Duration retentionSkew) {
        this.register = register;
        this.allowedAzp = Set.copyOf(allowedAzp);
        this.maxLifetime = maxLifetime;
        this.retentionSkew = retentionSkew;
    }

    public Verified verify(Facts f) {
        if (f.azp() == null || !allowedAzp.contains(f.azp())) {
            throw refuse(f, 403, "TOKEN_NOT_ALLOWED", "AZP_NOT_ALLOWED");
        }
        if (blank(f.subject()) || blank(f.customerId()) || blank(f.tenantId())) {
            throw refuse(f, 403, "TOKEN_NOT_ALLOWED", "NOT_A_CUSTOMER_TOKEN");
        }
        if (f.tenantHeader() != null && !f.tenantHeader().isBlank() && !f.tenantHeader().equals(f.tenantId())
                || f.customerHeader() != null && !f.customerHeader().isBlank() && !f.customerHeader().equals(f.customerId())) {
            throw refuse(f, 403, "CALLER_MISMATCH", "HEADER_DISAGREES_WITH_TOKEN");
        }
        if (blank(f.jti()) || f.issuedAt() == null || f.expiresAt() == null) {
            throw refuse(f, 401, "TOKEN_INVALID", "JTI_IAT_OR_EXP_MISSING");
        }
        if (Duration.between(f.issuedAt(), f.expiresAt()).compareTo(maxLifetime) > 0) {
            throw refuse(f, 401, "TOKEN_INVALID", "LIFETIME_ABOVE_CEILING");
        }
        if (!register.consume(f.tenantId(), f.jti(), f.expiresAt().plus(retentionSkew))) {
            throw refuse(f, 401, "TOKEN_INVALID", "TOKEN_REPLAYED");
        }
        return new Verified(f.tenantId(), f.customerId(), f.deviceId());
    }

    private Refused refuse(Facts f, int status, String code, String reason) {
        register.recordRefusal(f.tenantId(), reason, f.azp(), f.customerId(), f.jti());
        return new Refused(status, code, reason);
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
