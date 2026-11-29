package com.horus.bap.payments.application.service;

public class LimitExceeded extends RuntimeException {
    public LimitExceeded(String message) {
        super(message);
    }
}
