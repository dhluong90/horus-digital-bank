package com.horus.bap.payments.application.port.in;

/** What the order tells the decisions on held payments: it was held for a check, or it no longer is. Called inside the order's own transaction. */
public interface OrderHoldHooks {

    /** The hold begins now. */
    void orderHeld(String tenantId, String paymentId, String correlationId);

    /** The payment is no longer held: a proposal still waiting lapses. */
    void orderLeftHold(String tenantId, String paymentId, String correlationId);
}
