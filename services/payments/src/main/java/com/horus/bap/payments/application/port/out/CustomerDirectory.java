package com.horus.bap.payments.application.port.out;

import java.util.Optional;

/** What the bank's customer service knows about a party (PayNow registration, the block form). */
public interface CustomerDirectory {

    /** True when the mobile number or NRIC is the party's own on record. Throws {@link Unavailable} when customer cannot answer. */
    boolean ownsProxy(String tenantId, String partyId, String proxyType, String proxyValue);

    /** The party's name as the bank holds it; the scheme masks it for lookups. Throws {@link Unavailable} when customer cannot answer. */
    String holderName(String tenantId, String partyId);

    /** The party's full name, or empty when the bank has no such party. Throws {@link Unavailable} when customer cannot answer. */
    Optional<String> findHolderName(String tenantId, String partyId);

    final class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
