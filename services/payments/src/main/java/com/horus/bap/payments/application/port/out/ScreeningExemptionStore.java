package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.util.Optional;

/** The append-only {@code pay_screening_exemption} table (V29). */
public interface ScreeningExemptionStore {

    /** Inserts the row; false when the payment already has one (a retry). */
    boolean insert(ScreeningExemption exemption);

    Optional<ScreeningExemption> find(String tenantId, String paymentId);
}
