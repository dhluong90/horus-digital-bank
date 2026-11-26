package com.horus.bap.ledger.application.service;

public class HoldConflict extends RuntimeException {
    public HoldConflict(String message) {
        super(message);
    }
}
