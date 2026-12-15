package com.horus.bap.payments.application.service;

/** An operator tried to decide the hold of a payment that is their own (#304): someone else must. */
public class CallBackHoldSelfDecision extends RuntimeException {

    public CallBackHoldSelfDecision(String paymentId) {
        super("An operator cannot decide the call-back hold of their own payment " + paymentId);
    }
}
