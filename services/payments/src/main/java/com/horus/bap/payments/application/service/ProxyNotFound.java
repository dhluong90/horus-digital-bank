package com.horus.bap.payments.application.service;

/** The directory does not know the proxy, or knows it but cannot name-check it; the two are one answer. Carries no caller input by construction: the message is fixed (#364). */
public final class ProxyNotFound extends RuntimeException {
    public ProxyNotFound() {
        super("No registered name was found for this proxy.", null, false, false);
    }
}
