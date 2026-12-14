package com.horus.bap.payments.application.service;

public class KillSwitchChangeStateConflict extends RuntimeException {
    public KillSwitchChangeStateConflict(String message) {
        super(message);
    }
}
