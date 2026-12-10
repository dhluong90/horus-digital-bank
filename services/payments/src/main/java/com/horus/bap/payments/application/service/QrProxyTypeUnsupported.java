package com.horus.bap.payments.application.service;

/** The QR decodes, but the proxy type in it is not one the bank resolves; the supported types are never listed. Carries no caller input by construction: the message is fixed (#364). */
public final class QrProxyTypeUnsupported extends RuntimeException {
    public QrProxyTypeUnsupported() {
        super("This QR code type is not supported.", null, false, false);
    }
}
