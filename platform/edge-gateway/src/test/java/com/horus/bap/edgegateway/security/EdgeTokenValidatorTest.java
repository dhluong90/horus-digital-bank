package com.horus.bap.edgegateway.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class EdgeTokenValidatorTest {

    static final String ISSUER = "http://localhost:8180/realms/horus-bank";

    static Jwt token(String azp, List<String> aud) {
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("u").audience(aud).claim("azp", azp)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }

    private boolean accepts(Jwt jwt) {
        return !SecurityConfig.tokenValidator(ISSUER, "customer-bff", List.of("customer-pwa", "customer-bff")).validate(jwt).hasErrors();
    }

    @Test
    void aCustomerTokenFromTheBffClientIsAccepted() {
        assertTrue(accepts(token("customer-bff", List.of("customer-bff", "payments-bff"))));
        assertTrue(accepts(token("customer-pwa", List.of("customer-bff", "payments-bff"))));
    }

    @Test
    void aServiceTokenIsRefusedAtTheEdge() {
        assertFalse(accepts(token("payments-bff-svc", List.of("payment-process"))));
    }

    @Test
    void aTokenOfAnotherClientIsRefusedEvenWithTheBffAudience() {
        assertFalse(accepts(token("payment-process-svc", List.of("customer-bff"))));
    }
}
