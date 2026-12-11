package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
import java.util.List;

/** The payments service: PayNow proxy registration. Called with this service's token and the customer named in a verified header. */
public interface ProxyRegistrationsGateway {

    /** {@code replayed} is true when payments answered the first result of the same key again. */
    record Registered(ProxyRegistration registration, boolean replayed) {
    }

    Registered register(String tenantId, String customerId, String idempotencyKey, String proxyType, String proxyValue, String accountId,
                        String stepUpToken);

    List<ProxyRegistration> list(String tenantId, String customerId);

    void remove(String tenantId, String customerId, String idempotencyKey, String registrationId);
}
