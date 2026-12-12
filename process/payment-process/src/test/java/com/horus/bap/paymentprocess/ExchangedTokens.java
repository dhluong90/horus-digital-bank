package com.horus.bap.paymentprocess;

import java.time.Instant;
import java.util.UUID;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;

/** A token as the BFF's exchange gives it (ADR-0011): the customer and tenant, azp payments-bff-svc, a fresh jti, 60 seconds. */
final class ExchangedTokens {

    private ExchangedTokens() {
    }

    static JwtRequestPostProcessor jwt(String tenantId, String customerId) {
        return jwt(tenantId, customerId, j -> { });
    }

    /** The same token with more claims. */
    static JwtRequestPostProcessor jwt(String tenantId, String customerId, java.util.function.Consumer<org.springframework.security.oauth2.jwt.Jwt.Builder> more) {
        Instant now = Instant.now();
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> {
            j.jti(UUID.randomUUID().toString()).subject("u-" + customerId).claim("tenant_id", tenantId)
                    .claim("customer_id", customerId).claim("azp", "payments-bff-svc").issuedAt(now).expiresAt(now.plusSeconds(60));
            more.accept(j);
        });
    }
}
