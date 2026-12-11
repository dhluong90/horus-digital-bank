package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway.Registered;
import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
import java.util.List;

/** The signed-in customer links, lists and removes their own PayNow proxies. */
public interface ProxyRegistrationsUseCase {

    Registered register(String tenantId, String customerId, String idempotencyKey, String proxyType, String proxyValue, String accountId,
                        String stepUpToken);

    List<ProxyRegistration> list(String tenantId, String customerId);

    void remove(String tenantId, String customerId, String idempotencyKey, String registrationId);
}
