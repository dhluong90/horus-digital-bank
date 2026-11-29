package com.horus.bap.payments.application.service;

public class ProxyLookupAlreadyConfirmed extends RuntimeException {
    public ProxyLookupAlreadyConfirmed(String lookupId) {
        super("Proxy lookup " + lookupId + " is already confirmed");
    }
}
