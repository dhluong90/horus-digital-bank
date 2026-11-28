package com.horus.bap.customer.application.port.in;

import com.horus.bap.customer.domain.model.Party;

public interface PartyQuery {

    Party factsOf(String tenantId, String partyId);
}
