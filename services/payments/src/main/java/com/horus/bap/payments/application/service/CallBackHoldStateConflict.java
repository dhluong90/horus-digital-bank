package com.horus.bap.payments.application.service;

public class CallBackHoldStateConflict extends RuntimeException {
    public CallBackHoldStateConflict(String message) {
        super(message);
    }
}
