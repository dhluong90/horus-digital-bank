package com.horus.bap.ledger.application.service;

public class InvalidPostingRequest extends RuntimeException {
    private final String field;

    public InvalidPostingRequest(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
