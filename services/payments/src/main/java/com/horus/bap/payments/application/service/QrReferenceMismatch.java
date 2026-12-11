package com.horus.bap.payments.application.service;

/** The order's reference differs from the reference its QR fixes. Carries neither reference, by construction (#293). */
public final class QrReferenceMismatch extends RuntimeException {
    public QrReferenceMismatch() {
        super("The reference is fixed by the QR code.", null, false, false);
    }
}
