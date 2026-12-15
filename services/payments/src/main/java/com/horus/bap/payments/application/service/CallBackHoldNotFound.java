package com.horus.bap.payments.application.service;

public class CallBackHoldNotFound extends RuntimeException {
    public CallBackHoldNotFound(String paymentId) {
        super("No call-back hold for payment " + paymentId);
    }
}
