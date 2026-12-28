package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The decisions on held payments and their append-only audit (#676). Every call names the tenant. */
public interface HeldPaymentDecisionStore {

    /** False when a proposal already waits for the payment. */
    boolean insert(HeldPaymentDecision decision);

    Optional<HeldPaymentDecision> find(String tenantId, String decisionId);

    Optional<HeldPaymentDecision> findForUpdate(String tenantId, String decisionId);

    Optional<HeldPaymentDecision> findWaitingForUpdate(String tenantId, String paymentId);

    /** False when the stored version is not the one before {@code decision}. */
    boolean update(HeldPaymentDecision decision);

    /** Newest first, after the position given (both null for the first page). */
    List<HeldPaymentDecision> list(String tenantId, Status status, String paymentId, Instant beforeAt, String beforeId, int limit);

    /** The name check a payment is paid by, with what decides whether it can be renewed (#701). */
    record NameCheck(String paymentType, String creditorKind, String partyId, ProxyLookup lookup) {
    }

    /** The name check of each payment, by payment id. A payment that is not paid by a name check is not in the map. */
    Map<String, NameCheck> nameChecks(String tenantId, Collection<String> paymentIds);

    /** One row for the step the decision has just taken; {@code actorRole} is the role it was taken in. */
    void audit(HeldPaymentDecision decision, Person actor, String actorRole, String detail, Instant at);

    /**
     * A refused attempt, in a transaction of its own, so the row stays when the attempt rolls back. {@code decisionId} and {@code outcome}
     * are null when not known; {@code code} is the refusal code the caller got.
     */
    void refused(String tenantId, String paymentId, String decisionId, String outcome, Person actor, String actorRole, String step, String code);
}
