package com.horus.bap.customer.application.port.out;

import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Alert;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.util.List;
import java.util.Optional;

public interface CustomerStore {

    Optional<Party> party(String tenantId, String partyId);

    Optional<AccountRelationship> accountRelationship(String tenantId, String partyId, String accountId);

    List<AccountRelationship> accountRelationshipsOfParty(String tenantId, String partyId);

    List<Payee> payeesOfParty(String tenantId, String partyId);

    Optional<Payee> payee(String tenantId, String payeeId);

    void insertAlert(Alert alert);

    List<Alert> alertsOfParty(String tenantId, String partyId);
}
