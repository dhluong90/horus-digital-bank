package com.horus.bap.payments.application.service;

/** The lookup belongs to another party, or was not made from the same proxy or QR payload as the order. Carries no caller input by construction: the message is fixed (#364). */
public final class ProxyLookupMismatch extends RuntimeException {
    public ProxyLookupMismatch() {
        super("The proxy lookup does not belong to this payment.", null, false, false);
    }
}
