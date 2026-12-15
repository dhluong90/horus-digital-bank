package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ScreeningExemption;

/** Writes {@code payments.order.screening-exempted.v1} to the outbox, in the same transaction as the audit row (D-110). */
public interface ScreeningExemptionEvents {

    void exempted(ScreeningExemption exemption);
}
