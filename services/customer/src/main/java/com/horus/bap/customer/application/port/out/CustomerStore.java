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

    /** The payee only when it is the party's; empty for an unknown id or another party's payee. */
    Optional<Payee> payeeOfParty(String tenantId, String partyId, String payeeId);

    long countPayees(String tenantId, String partyId);

    /** False when the party already has a payee for this destination (unique target). */
    boolean insertPayee(Payee payee, String targetKey);

    boolean renamePayee(String tenantId, String partyId, String payeeId, String name, java.time.Instant at);

    boolean deletePayee(String tenantId, String partyId, String payeeId);

    /** Sets first_paid_at when it is still empty; true when this call set it. */
    boolean markPayeePaid(String tenantId, String partyId, String payeeId, java.time.Instant at);

    void appendPayeeAudit(String tenantId, String auditId, String payeeId, String partyId, String action, String detail,
                          String authorisationRef, String authMethod, String actor, String correlationId, java.time.Instant at);

    void insertAlert(Alert alert);

    List<Alert> alertsOfParty(String tenantId, String partyId);
}
