package com.horus.bap.customer.application.service.screening;

/** A screening step the service refuses; the status and code go to the caller as a problem answer. */
public class ScreeningRefused extends RuntimeException {
    private final int status;
    private final String code;

    public ScreeningRefused(int status, String code, String message) {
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
