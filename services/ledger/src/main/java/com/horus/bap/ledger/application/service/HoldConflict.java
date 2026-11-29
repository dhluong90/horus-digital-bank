package com.horus.bap.ledger.application.service;

public class HoldConflict extends RuntimeException {

    private final String code;

    public HoldConflict(String message) {
        this("HOLD_STATE_CONFLICT", message);
    }

    public HoldConflict(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
