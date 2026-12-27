package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Hold;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Holds, decisions and their append-only audit. Every call names the tenant. */
public interface HeldPaymentStore {

    /** The database clock, so every replica agrees on when a hold ends. */
    Instant now();

    /** The hold of a payment; a later hold of the same payment replaces the earlier one. */
    void saveHold(String tenantId, String paymentId, Hold hold);

    Optional<Hold> findHold(String tenantId, String paymentId);

    /** False when a proposal already waits for the payment. */
    boolean insert(HeldPaymentDecision decision);

    Optional<HeldPaymentDecision> find(String tenantId, String decisionId);

    Optional<HeldPaymentDecision> findForUpdate(String tenantId, String decisionId);

    Optional<HeldPaymentDecision> findWaitingForUpdate(String tenantId, String paymentId);

    /** False when the stored version is not the one before {@code decision}. */
    boolean update(HeldPaymentDecision decision);

    /** Newest first, after the position given (both null for the first page). */
    List<HeldPaymentDecision> list(String tenantId, Status status, String paymentId, Instant beforeAt, String beforeId, int limit);

    /** One row for the step the decision has just taken; {@code actorRole} is the role it was taken in. */
    void audit(HeldPaymentDecision decision, Person actor, String actorRole, String detail, Instant at);

    /**
     * A refused attempt, in a transaction of its own, so the row stays when the attempt rolls back. {@code decisionId} and {@code outcome}
     * are null when not known; {@code code} is the refusal code the caller got.
     */
    void refused(String tenantId, String paymentId, String decisionId, String outcome, Person actor, String actorRole, String step, String code);
}
