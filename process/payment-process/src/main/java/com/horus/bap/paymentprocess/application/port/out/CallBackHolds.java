package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import java.util.List;
import java.util.Optional;

/** Read model of the hold of a payment, kept so the case read can show the customer's hold screen without a call to payments (#304). */
public interface CallBackHolds {

    void save(String tenantId, String paymentId, Hold hold);

    Optional<Hold> find(String tenantId, String paymentId);

    /** A payment of the customer that is still held for the call-back, with its hold. Newest first. */
    record HeldPayment(String paymentId, Hold hold) {
    }

    /** The customer's own pending payments whose hold is {@code HELD}, newest first, at most {@code limit}. Never another customer's. */
    List<HeldPayment> findHeld(String tenantId, String customerId, int limit);
}
