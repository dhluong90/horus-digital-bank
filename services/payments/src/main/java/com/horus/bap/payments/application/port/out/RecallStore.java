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

    void update(Recall r);

    void audit(String tenantId, String recallId, String action, String actor, String detail, Instant at);

    /** Records a hub event id in the inbox; false when it was seen before. */
    boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId);
}
