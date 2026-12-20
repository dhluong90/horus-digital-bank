package com.horus.bap.paymenthubacl.application.port.out;

import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The ACL's own record (payment flow design 7.6): one row per submission, an append-only log of every submission, status,
 * recall request and hub message, and the inbox on the hub's message id. Every method joins the caller's transaction.
 */
public interface MessageLog {

    Optional<Submission> findByPaymentId(String tenantId, String paymentId);

    Optional<Submission> findByEndToEndId(String tenantId, String endToEndId);

    /** Which of these end-to-end ids this tenant has a submission for; used by the daily order report (#351). */
    Set<String> knownEndToEndIds(String tenantId, Collection<String> endToEndIds);

    /**
     * The submissions of this tenant, and of one service level when given, created in {@code [from, to)} that may be at the hub:
     * written before the call, acknowledged or unconfirmed. Refused, not sent, rejected and final "not received" are not. At most
     * {@code limit} rows, oldest first; used by the daily order report for orders the hub's report does not list (#351).
     */
    List<SentOrder> sentBetween(String tenantId, Instant from, Instant to, ServiceLevel serviceLevel, int limit);

    /** Inserts the row; false when the payment id or the end-to-end id is already known in this tenant. */
    boolean insert(Submission submission);

    /**
     * Sets the state. A state other than {@code ACKNOWLEDGED} or {@code UNCONFIRMED} takes the order out of the poller's
     * queue; those two keep the order's place, or put it in the queue at {@code firstPollAt} when it has none.
     */
    void updateState(String tenantId, String paymentId, SubmissionState state, String hubReference, Instant firstPollAt);

    /**
     * Records the latest status the ACL learned. A final status ({@code ACSC}, {@code RJCT}, {@code RETURNED}) is never
     * overwritten by a later non-final one, but {@code RETURNED} still follows {@code ACSC}. A final status takes the order
     * out of the poller's queue; any new status restarts its backoff.
     */
    void recordLastStatus(String tenantId, String paymentId, HubStatus status);

    /** Appends one entry; {@code kind} is for example SUBMIT, ACK, STATUS, RECALL_REQUEST, RECALL_ANSWER. */
    void append(String tenantId, String paymentId, String uetr, String kind, String detail);

    /** Records the hub message id in the inbox; false when it was seen before. */
    boolean firstSeen(String tenantId, String hubMessageId);

    /**
     * Claims up to {@code limit} orders whose next poll is due, fairly across tenants (each tenant is one bank and one
     * hub): the earliest due order of every tenant first, then the second, and so on. Rows another replica holds are
     * skipped. Call it in a short transaction and move each claimed order's next poll with {@link #reschedule} in the
     * same transaction, so the hub is called after the commit and no two replicas poll one order in the same round.
     */
    List<DueOrder> claimDue(Instant now, int limit);

    void reschedule(String tenantId, String paymentId, Instant nextPollAt);

    /** An order this ACL sent, for the report's ours-only side; {@code sentAt} is the time its row was written. */
    record SentOrder(String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel, SubmissionState state, Instant sentAt) {
    }

    /** One claimed order and the number of polls since it last learned a status. */
    record DueOrder(Submission submission, int attempts) {
    }
}
