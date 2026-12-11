package com.horus.bap.customer.application.service;

/** A payee change the customer service refuses; the code and status go to the caller as a problem answer. */
public class PayeeRefused extends RuntimeException {
    private final int status;
    private final String code;

    public PayeeRefused(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
