package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.HeldPaymentDecision;

/** Announces the state a decision has just reached, in the transaction of the change. */
public interface HeldPaymentEvents {

    void changed(HeldPaymentDecision decision, String correlationId);
}
