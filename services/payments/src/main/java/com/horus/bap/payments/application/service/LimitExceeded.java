package com.horus.bap.payments.application.service;

public class LimitExceeded extends RuntimeException {

    /** Which limit refused: the one for a single payment, or the one for the day. */
    public enum Kind { PER_PAYMENT_LIMIT_EXCEEDED, DAILY_LIMIT_EXCEEDED }

    private final Kind kind;

    public LimitExceeded(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
