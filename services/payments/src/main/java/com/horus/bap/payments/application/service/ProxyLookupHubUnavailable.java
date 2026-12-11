package com.horus.bap.payments.application.service;

/** The hub could not be reached for a name check. Nothing was stored or held; the same check may be made again. */
public final class ProxyLookupHubUnavailable extends RuntimeException {

    public ProxyLookupHubUnavailable(Throwable cause) {
        super("The payment hub could not be reached for the name check.", cause, false, false);
    }
}
