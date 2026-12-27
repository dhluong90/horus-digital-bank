package com.horus.bap.payments.application.port.out;

import java.time.Instant;

/** The trail of reads of a lookup's registered payee name: who, for which tenant and lookup, when. It never holds the name. */
public interface RegisteredNameReadAudit {

    /** Records one read, found or not, and commits at once so a refused or failed read is still on the trail. */
    void record(String tenantId, String lookupId, String caller, boolean found, Instant at, String kind);

    /** What was read: the registered name of a lookup. */
    String REGISTERED_NAME = "REGISTERED_NAME";
    /** What was read: the proxy kind and value of a lookup (#717). */
    String PAYEE = "PAYEE";
}
