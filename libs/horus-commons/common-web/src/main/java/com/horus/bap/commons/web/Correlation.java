package com.horus.bap.commons.web;

import org.slf4j.MDC;

/** The correlation id of the current request (AP-15). */
public final class Correlation {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private Correlation() {
    }

    /** The id of the running request, or a fresh one outside a request (timers, relays). */
    public static String current() {
        String id = MDC.get(MDC_KEY);
        return id != null ? id : Ulid.next();
    }
}
