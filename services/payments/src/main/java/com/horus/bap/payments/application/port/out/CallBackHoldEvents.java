package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.CallBackHold;

/** Writes the call-back hold events to the outbox, in the same transaction as the state change (#304). */
public interface CallBackHoldEvents {

    /** One event per change: {@code payments.callback-hold.<held|released|cancelled|expired>.v1}. */
    void changed(CallBackHold hold, String correlationId);
}
