package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ProxyRegistration;

/** Records the registration event (the audit trail of the change) in the same transaction as the state change. */
public interface ProxyRegistrationEvents {

    void registered(ProxyRegistration registration, String correlationId);

    void removed(ProxyRegistration registration, String correlationId);
}
