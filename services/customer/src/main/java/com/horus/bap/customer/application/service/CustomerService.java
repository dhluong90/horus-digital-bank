package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.PartyQuery;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.util.List;

public class CustomerService implements PartyQuery {

    private final CustomerStore store;

    public CustomerService(CustomerStore store) {
        this.store = store;
    }

    @Override
    public Party factsOf(String tenantId, String partyId) {
        return store.party(tenantId, partyId)
                .orElseThrow(() -> new NotFound("PARTY_NOT_FOUND", "Party " + partyId + " not found"));
    }

    @Override
    public AccountRelationship relationshipOf(String tenantId, String partyId, String accountId) {
        return store.accountRelationship(tenantId, partyId, accountId)
                .orElseGet(() -> AccountRelationship.unlinked(tenantId, partyId, accountId));
    }

    @Override
    public List<Payee> payeesOf(String tenantId, String partyId) {
        return store.payeesOfParty(tenantId, partyId);
    }

    @Override
    public Payee payeeFacts(String tenantId, String payeeId) {
        return store.payee(tenantId, payeeId)
                .orElseThrow(() -> new NotFound("PAYEE_NOT_FOUND", "Payee " + payeeId + " not found"));
    }
}
