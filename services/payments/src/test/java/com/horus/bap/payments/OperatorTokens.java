package com.horus.bap.payments;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** The tokens the operator API tests send: an operator session, and the other kinds of token that must be refused. */
final class OperatorTokens {

    private OperatorTokens() {
    }

    private static final SimpleGrantedAuthority[] SCOPES = {
        new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
        new SimpleGrantedAuthority("SCOPE_payments:operator")};

    /** A person who signed in as an operator through the operator client. */
    static RequestPostProcessor operator(String tenant, String subject) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject(subject).claim("azp", "payments-operator")
                .claim("preferred_username", subject).claim("realm_access", Map.of("roles", List.of("payments-operator"))))
            .authorities(SCOPES);
    }

    /** A customer's token as the BFF holds it: it names the customer and comes from a customer client. */
    static RequestPostProcessor customer(String tenant, String customerId) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject("u-" + customerId).claim("customer_id", customerId)
                .claim("azp", "customer-pwa")).authorities(SCOPES);
    }

    /** The short-lived token the BFF exchanged for a customer's: same scopes, names the customer, other client. */
    static RequestPostProcessor exchanged(String tenant, String customerId) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject("u-" + customerId).claim("customer_id", customerId)
                .claim("azp", "payments-bff-svc")).authorities(SCOPES);
    }

    /** A service account with the payments scopes, as payment-process or the BFF hold. */
    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject("sa-1").claim("azp", "payment-process-svc")
                .claim("preferred_username", "service-account-payment-process-svc")).authorities(SCOPES);
    }

    /** A person with the right client but no operator role. */
    static RequestPostProcessor noRole(String tenant, String subject) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject(subject).claim("azp", "payments-operator")
                .claim("preferred_username", subject)).authorities(SCOPES);
    }
}
