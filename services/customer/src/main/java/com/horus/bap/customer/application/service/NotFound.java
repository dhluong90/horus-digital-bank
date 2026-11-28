package com.horus.bap.customer.application.service;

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
