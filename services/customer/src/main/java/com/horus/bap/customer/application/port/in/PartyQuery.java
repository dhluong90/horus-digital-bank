package com.horus.bap.customer.application.port.in;

import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Party;

public interface PartyQuery {

    Party factsOf(String tenantId, String partyId);

    AccountRelationship relationshipOf(String tenantId, String partyId, String accountId);
}
