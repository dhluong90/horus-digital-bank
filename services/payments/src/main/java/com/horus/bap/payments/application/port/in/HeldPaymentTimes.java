package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.HoldTime;
import java.time.Instant;

/** When the hold of a payment held for a check ends (#674, D-146). Payments is the one source of that time. */
public interface HeldPaymentTimes {

    /**
     * The hold of a held order.
     *
     * @param heldSince when the order last changed: the start of a hold made before its end was stored
     */
    HoldTime holdOf(String tenantId, String paymentId, Instant heldSince);

    /** True when the hold has reached its end by the database clock. */
    boolean ended(String tenantId, String paymentId, Instant heldSince);
}
