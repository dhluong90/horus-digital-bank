package com.horus.bap.payments.application.service;

public class ProxyLookupNotFound extends RuntimeException {
    public ProxyLookupNotFound(String lookupId) {
        super("Proxy lookup " + lookupId + " not found");
    }
}
