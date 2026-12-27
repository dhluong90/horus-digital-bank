package com.horus.bap.payments.application.port.out;

import java.time.Instant;

/** The trail of reads of a lookup's registered payee name: who, for which tenant and lookup, when. It never holds the name. */
public interface RegisteredNameReadAudit {

    /** Records one read, found or not, and commits at once so a refused or failed read is still on the trail. */
    void record(String tenantId, String lookupId, String caller, boolean found, Instant at, String kind);

    /** The same for the holder of an account at this bank (#744): also the customer it was read for, and whether as a payee the bank knows. */
    void recordOwnBank(String tenantId, String accountId, String caller, String partyId, boolean knownPayee, boolean found, Instant at);

    /** What was read: the registered name of a lookup. */
    String REGISTERED_NAME = "REGISTERED_NAME";
    /** What was read: the proxy kind and value of a lookup (#717). */
    String PAYEE = "PAYEE";
    /** What was read: the holder's name of an account at this bank; the lookup is the account (#744). */
    String OWN_BANK_NAME = "OWN_BANK_NAME";
}
