package com.horus.bap.customer.application.port.out;

import java.util.Optional;

/** The mobile number and NRIC held for a party. Used to compare only; neither is ever returned to a caller. */
public interface PartyIdentifiers {

    /** Empty when the party is unknown in this tenant; a present record may hold nulls. */
    Optional<Held> of(String tenantId, String partyId);

    record Held(String mobile, String nric) {
    }
}
