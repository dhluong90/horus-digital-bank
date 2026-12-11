package com.horus.bap.payments.application.service;

/** The hub did not answer a name check in time. Nothing was stored or held; the same check may be made again. */
public final class ProxyLookupHubTimeout extends RuntimeException {

    public ProxyLookupHubTimeout(Throwable cause) {
        super("The payment hub did not answer the name check in time.", cause, false, false);
    }
}
