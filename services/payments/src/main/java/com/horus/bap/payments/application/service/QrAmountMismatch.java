package com.horus.bap.payments.application.service;

/** The order's amount differs from the amount its QR fixes. Carries neither amount, by construction (#293). */
public final class QrAmountMismatch extends RuntimeException {
    public QrAmountMismatch() {
        super("The amount is fixed by the QR code.", null, false, false);
    }
}
