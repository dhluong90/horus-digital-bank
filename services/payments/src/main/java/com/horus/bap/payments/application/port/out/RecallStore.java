package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.Recall;
import java.time.Instant;
import java.util.Optional;

/** Recall cases and their append-only audit (#319). Every query carries the tenant. */
public interface RecallStore {

    /** False when the id exists, or the payment already has a case that is not finished. */
    boolean insert(Recall r);

    Optional<Recall> find(String tenantId, String recallId);

    Optional<Recall> findForUpdate(String tenantId, String recallId);

    /** The newest case of the payment, finished or not. */
    Optional<Recall> latestForPayment(String tenantId, String paymentId);

    Optional<Recall> findByHubRecallId(String tenantId, String hubRecallId);

    /** The case of the payment that is waiting for the hub's answer. */
    Optional<Recall> sentForPayment(String tenantId, String paymentId);

    /** Cases in the status, oldest first, for the operator's queue. */
    java.util.List<Recall> listByStatus(String tenantId, Recall.Status status, int limit);

    /** A case the sweeper has taken: the tenant and the id. */
    record Due(String tenantId, String recallId) {
    }

    /**
     * Takes up to {@code batch} APPROVED cases the hub has not taken and that are due, with {@code FOR UPDATE SKIP LOCKED}, and
     * moves each one's next attempt to {@code leaseUntil} so another replica leaves it alone while this one calls the hub. A
     * case is due when its next attempt has passed, or, having had none, when it was approved before {@code approvedBefore}.
     * Stalled cases are not taken. Runs in its own short transaction, before the hub is called.
     */
    java.util.List<Due> claimDueSends(Instant now, Instant approvedBefore, Instant leaseUntil, int batch);

    /** Counts one failed send of the case (in the transaction that holds its row) and returns the failures so far. */
    int recordSendFailure(String tenantId, String recallId);

    /** The case waits until {@code at} for its next attempt. */
    void scheduleNextSend(String tenantId, String recallId, Instant at);

    /** The case is out of attempts: the sweeper leaves it alone. */
    void markSendStalled(String tenantId, String recallId, Instant at);

    void update(Recall r);

    void audit(String tenantId, String recallId, String action, String actor, String detail, Instant at);

    /** Records a hub event id in the inbox; false when it was seen before. */
    boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId);
}
