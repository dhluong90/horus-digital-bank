package com.horus.bap.paymenthubacl.application.port.out;

import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.util.List;
import java.util.Optional;

/**
 * The ACL's own record (payment flow design 7.6): one row per submission, an append-only log of every submission, status,
 * recall request and hub message, and the inbox on the hub's message id. Every method joins the caller's transaction.
 */
public interface MessageLog {

    Optional<Submission> findByPaymentId(String tenantId, String paymentId);

    Optional<Submission> findByEndToEndId(String tenantId, String endToEndId);

    /** Inserts the row; false when the payment id or the end-to-end id is already known in this tenant. */
    boolean insert(Submission submission);

    void updateState(String tenantId, String paymentId, SubmissionState state, String hubReference);

    void recordLastStatus(String tenantId, String paymentId, HubStatus status);

    /** Appends one entry; {@code kind} is for example SUBMIT, ACK, STATUS, RECALL_REQUEST, RECALL_ANSWER. */
    void append(String tenantId, String paymentId, String uetr, String kind, String detail);

    /** Records the hub message id in the inbox; false when it was seen before. */
    boolean firstSeen(String tenantId, String hubMessageId);

    /** Submissions that reached the hub, or may have, and have no final status yet; for the poller. */
    List<Submission> open(int limit);
}
