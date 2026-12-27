package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.HoldTime;
import java.time.Instant;
import java.util.Optional;

/** The start and end of each hold for a check (#674). Every call names the tenant. */
public interface HeldPaymentStore {

    /** The database clock, so every replica agrees on when a hold ends. */
    Instant now();

    /** The hold of a payment and whether its caller waits for the decision; a later hold of the same payment replaces the earlier one. */
    void saveHold(String tenantId, String paymentId, HoldTime hold, boolean waitsForDecision);

    Optional<HoldTime> findHold(String tenantId, String paymentId);

    /** True only when the caller of this very hold said that it waits. False without a row and for a row an older replica wrote. */
    boolean waitsForDecision(String tenantId, String paymentId);
}
