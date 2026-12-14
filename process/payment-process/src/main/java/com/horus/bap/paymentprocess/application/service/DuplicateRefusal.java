package com.horus.bap.paymentprocess.application.service;

/** The customer's answer to the repeat warning cannot be delivered. {@code status} is the HTTP status of the answer. */
public class DuplicateRefusal extends RuntimeException {
    private final int status;
    private final String code;

    public DuplicateRefusal(int status, String code, String message) {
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
