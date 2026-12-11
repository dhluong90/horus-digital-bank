package com.horus.bap.customer.application.port.out;

import java.util.Optional;

/** The mobile number and NRIC fingerprint held for a party. Used to compare only; neither is ever returned to a caller. */
public interface PartyIdentifiers {

    /** Empty when the party is unknown in this tenant; a present record may hold nulls. */
    Optional<Held> of(String tenantId, String partyId);

    /** {@code nricHmac} is the hex HMAC of the NRIC; the NRIC itself is never stored. */
    record Held(String mobile, String nricHmac) {

        @Override
        public String toString() {
            return "Held[redacted]";
        }
    }
}
