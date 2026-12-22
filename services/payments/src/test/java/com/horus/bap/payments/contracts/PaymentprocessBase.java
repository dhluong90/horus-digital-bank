package com.horus.bap.payments.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Base of the payment-process contracts. The calls carry the token payment-process-svc holds: the narrow trace-write scope plus
 * svc:on-behalf, as in OpsApiTest (#332).
 */
public abstract class PaymentprocessBase extends ContractBase {

    @Override
    protected RequestPostProcessor callerToken() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.trace-write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }
}
