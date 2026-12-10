package com.horus.bap.customer.application.port.in;

import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.util.List;

public interface PartyQuery {

    Party factsOf(String tenantId, String partyId);

    AccountRelationship relationshipOf(String tenantId, String partyId, String accountId);

    /** Every account linked to the party in this tenant, ordered by account id; empty when there is none. */
    List<AccountRelationship> relationshipsOf(String tenantId, String partyId);

    List<Payee> payeesOf(String tenantId, String partyId);

    Payee payeeFacts(String tenantId, String payeeId);
}
