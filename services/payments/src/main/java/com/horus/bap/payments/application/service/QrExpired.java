package com.horus.bap.payments.application.service;

/** The QR decodes, but the expiry date in it has passed. Carries no caller input by construction: the message is fixed (#293). */
public final class QrExpired extends RuntimeException {
    public QrExpired() {
        super("This QR code has expired.", null, false, false);
    }
}
