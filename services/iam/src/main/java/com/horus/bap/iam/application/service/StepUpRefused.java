package com.horus.bap.iam.application.service;

/** A step-up call refused, with the HTTP status and the stable code the contract lists. */
public class StepUpRefused extends RuntimeException {

    private final int status;
    private final String code;

    public StepUpRefused(int status, String code, String message) {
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
