package com.horus.bap.payments.application.service;

public class ControlVersionConflict extends RuntimeException {
    public ControlVersionConflict(String message) {
        super(message);
    }
}
