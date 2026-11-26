package com.horus.bap.ledger.application.service;

/** An entity of the caller's tenant was not found. The code is the API error code. */
public class NotFound extends RuntimeException {
    private final String code;

    public NotFound(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
