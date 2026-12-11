package com.horus.bap.paymentprocess.application.service;

/** The customer's step-up token cannot be handed to the waiting payment. {@code status} is the HTTP status of the answer. */
public class StepUpRefusal extends RuntimeException {
    private final int status;
    private final String code;

    public StepUpRefusal(int status, String code, String message) {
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
