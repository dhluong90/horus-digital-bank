package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class CallerTest {

    private static Jwt jwt(String tenantId, List<String> allowedTenants) {
        Jwt.Builder builder = Jwt.withTokenValue("tok").header("alg", "none").subject("svc-payment-process");
        if (tenantId != null) {
            builder.claim(Caller.TENANT_CLAIM, tenantId);
        }
        if (allowedTenants != null) {
            builder.claim(Caller.ALLOWED_TENANTS_CLAIM, allowedTenants);
        }
        return builder.build();
    }

    @Test
    void matchingTenantHeaderPasses() {
        Caller caller = Caller.from(jwt("bank-a", null), "bank-a", "C-1001", true);
        assertEquals("bank-a", caller.tenantId());
        assertEquals("C-1001", caller.customerId());
    }

    @Test
    void mismatchedTenantHeaderReturns403Problem() {
        ProblemException ex = assertThrows(ProblemException.class,
                () -> Caller.from(jwt("bank-a", null), "bank-b", "C-1001", true));
        assertEquals(403, ex.status());
        assertEquals("TENANT_FORBIDDEN", ex.code());
    }

    @Test
    void allowedTenantsClaimAuthorizesTargetTenantAndRejectsOthers() {
        Jwt multiTenant = jwt("bank-a", List.of("bank-a", "bank-b"));
        assertEquals("bank-b", Caller.from(multiTenant, "bank-b", null, true).tenantId());

        ProblemException denied = assertThrows(ProblemException.class,
                () -> Caller.from(multiTenant, "bank-c", null, true));
        assertEquals(403, denied.status());
        assertEquals("TENANT_FORBIDDEN", denied.code());

        Jwt wildcard = jwt("bank-a", List.of("*"));
        assertEquals("bank-z", Caller.from(wildcard, "bank-z", null, true).tenantId());
    }

    @Test
    void nonOnBehalfCallerCannotSwitchTenantEvenWithAllowedTenants() {
        Jwt multiTenant = jwt("bank-a", List.of("bank-a", "bank-b"));
        ProblemException denied = assertThrows(ProblemException.class,
                () -> Caller.from(multiTenant, "bank-b", null, false));
        assertEquals(403, denied.status());
        assertEquals("TENANT_FORBIDDEN", denied.code());
    }

    /** #400: only a delegated service token (scope svc:on-behalf) may name a customer; a header sent by the app is never read. */
    @Test
    void xCustomerIdIsHonouredOnlyForATokenWithTheOnBehalfScope() {
        Jwt customerToken = Jwt.withTokenValue("tok").header("alg", "none").subject("kc-satish")
                .claim(Caller.TENANT_CLAIM, "bank-a").claim(Caller.CUSTOMER_CLAIM, "C-1001").build();
        assertEquals("C-1001", Caller.from(customerToken, null, "C-9999", false).customerId());
        assertEquals("C-9999", Caller.from(customerToken, null, "C-9999", true).customerId());
    }
}
