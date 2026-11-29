package com.horus.bap.payments.application.service;

public class ProxyLookupExpired extends RuntimeException {
    public ProxyLookupExpired(String lookupId) {
        super("Proxy lookup " + lookupId + " has expired");
    }
}
