package com.horus.bap.payments.application.port.in;

/** What the order tells the hold for a check: it was held, or it no longer is. Called inside the order's own transaction (#674). */
public interface OrderHoldHooks {

    /** The hold begins now. {@code waitsForDecision}: the caller waits and sends the payment on when it is let go. */
    void orderHeld(String tenantId, String paymentId, boolean waitsForDecision, String correlationId);

    /** The payment is no longer held. */
    void orderLeftHold(String tenantId, String paymentId, String correlationId);
}
