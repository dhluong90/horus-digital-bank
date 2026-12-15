package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.CallBackContact;
import java.util.Optional;

/** The customer's call-back contact, read through the customer service's API (it owns the number and masks it). */
public interface CustomerContacts {

    /** Empty when the customer service has no number for the party or cannot be reached: the hold screen then shows no number. */
    Optional<CallBackContact> find(String tenantId, String partyId);
}
