package com.horus.bap.customer.application.port.in;

import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.util.List;

public interface PartyQuery {

    Party factsOf(String tenantId, String partyId);

    AccountRelationship relationshipOf(String tenantId, String partyId, String accountId);

    List<Payee> payeesOf(String tenantId, String partyId);

    Payee payeeFacts(String tenantId, String payeeId);
}
