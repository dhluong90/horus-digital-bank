package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.ProxyRegistrationEvents;
import com.horus.bap.payments.domain.model.ProxyRegistration;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code payments.proxy-registration.registered.v1} and {@code .removed.v1}: no full proxy value, no step-up token. */
public class OutboxProxyRegistrationEvents implements ProxyRegistrationEvents {

    private final Outbox outbox;

    public OutboxProxyRegistrationEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void registered(ProxyRegistration r, String correlationId) {
        outbox.append(r.tenantId(), "payments.proxy-registration.registered.v1", r.registrationId(), correlationId, null, data(r, "ACTIVE"));
    }

    @Override
    public void removed(ProxyRegistration r, String correlationId) {
        outbox.append(r.tenantId(), "payments.proxy-registration.removed.v1", r.registrationId(), correlationId, null, data(r, "REMOVED"));
    }

    private static Map<String, Object> data(ProxyRegistration r, String status) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("registrationId", r.registrationId());
        d.put("partyId", r.partyId());
        d.put("proxyType", r.proxyType());
        d.put("maskedProxy", r.maskedProxy());
        d.put("accountId", r.accountId());
        d.put("authorisationRef", r.authorisationRef());
        d.put("status", status);
        return d;
    }
}
