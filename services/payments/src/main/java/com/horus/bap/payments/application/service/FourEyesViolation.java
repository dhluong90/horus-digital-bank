package com.horus.bap.payments.application.service;

public class FourEyesViolation extends RuntimeException {
    public FourEyesViolation(String message) {
        super(message);
    }
}
