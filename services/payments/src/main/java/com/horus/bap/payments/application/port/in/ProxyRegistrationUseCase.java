package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ProxyRegistration;
import java.util.List;

/** A customer links a PayNow proxy to one of their accounts, lists their proxies and removes one (#295). */
public interface ProxyRegistrationUseCase {

    /** {@code stepUpToken} is spent here, once, with a binding rebuilt from these facts; it is never stored. */
    ProxyRegistration register(String tenantId, String customerId, String key, String proxyType, String proxyValue, String accountId,
                               String stepUpToken, String correlationId);

    List<ProxyRegistration> list(String tenantId, String customerId);

    /** A registration of another customer, or none, is {@code 404 PROXY_REGISTRATION_NOT_FOUND}. */
    void remove(String tenantId, String customerId, String key, String registrationId, String correlationId);
}
