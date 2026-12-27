package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.Recall;
import java.time.Instant;
import java.util.Optional;

/** Recall cases (#319, D-113). The customer is the maker; an operator, never the same identity, decides. */
public interface RecallUseCase {

    /**
     * @param stepUpToken the customer's one-time step-up token, needed only when the step-up rule says so; spent here, never stored
     * @param deviceId    the device the signed-in session names, for the new-device cooling-off; null when it names none
     */
    record Request(String tenantId, String partyId, String paymentId, String reason, String evidence, String key, String correlationId,
                   String stepUpToken, String deviceId) {
        public Request(String tenantId, String partyId, String paymentId, String reason, String evidence, String key, String correlationId) {
            this(tenantId, partyId, paymentId, reason, evidence, key, correlationId, null, null);
        }
    }

    /**
     * Opens a case for a settled payment inside the window (D-113, D-139). The same key returns the same case; a second request for a
     * payment that already has an open case returns that case. Where the step-up rule asks for step-up, a request with no valid
     * token is {@code 422 STEP_UP_REQUIRED} or {@code STEP_UP_INVALID} and nothing is stored. More than the daily cap of requests
     * is {@code 422 RECALL_DAILY_LIMIT_REACHED}. The case, its audit row, the {@code requested} event and the customer's alert
     * commit together.
     */
    Recall request(Request r);

    /**
     * What the customer may do with one payment of theirs now: whether a recall can be asked for, why not, and whether the request
     * will need step-up. The same checks as {@link #request}, with nothing stored. 404 for a payment that is not the customer's.
     */
    Assessment assess(String tenantId, String partyId, String paymentId, String deviceId);

    /** @param reasonCode why a recall cannot be asked for now, null when it can; @param message the plain words for it */
    record Assessment(boolean allowed, String reasonCode, String message, boolean stepUpRequired) {
    }

    /** The recall reasons the customer may choose, in the order to list them, and the limits of the form. */
    ReasonList reasons();

    record Reason(String code, String label) {
    }

    record ReasonList(java.util.List<Reason> reasons, int maxEvidenceLength, int windowDays) {
    }

    /** The result of one try to send an approved case: the case now, and whether the hub did not answer in time. */
    record SendResult(Recall recall, boolean hubNoAnswer) {
    }

    /** Like {@link #send}, and says whether the hub did not answer, so a sweep can stop at the first one that does not. */
    SendResult trySend(String tenantId, String recallId, String correlationId);

    /** The customer's own case, or 404. */
    Recall get(String tenantId, String partyId, String recallId);

    Optional<Recall> latestForPayment(String tenantId, String partyId, String paymentId);

    /** What an operator reads about the payment of a case (#683, D-152): the payee's name is masked, or null when the payment keeps none. */
    record PaymentFacts(com.horus.bap.commons.money.Money amount, String payeeMasked, String paymentType, Instant paidAt) {
    }

    /** The payment behind a case, read by the tenant of the case; empty when there is no such order. */
    Optional<PaymentFacts> paymentOf(Recall recall);

    /** The same for a list of one tenant's cases, by payment id, read in one query. */
    java.util.Map<String, PaymentFacts> paymentsOf(String tenantId, java.util.List<Recall> recalls);

    /** The operator's queue: cases in one status, oldest first. */
    java.util.List<Recall> list(String tenantId, Recall.Status status, int limit);

    /** For the process that drives the case: no customer in the call. */
    Recall read(String tenantId, String recallId);

    /**
     * The operator who decides. {@code linkedCustomerIds} are the customer identities the same person holds (an employee who is
     * also a customer); {@code null} means the token does not say, and the service then refuses (fail closed). An empty set means
     * the operator is known to be no customer.
     */
    record Operator(String id, java.util.Set<String> linkedCustomerIds) {
    }

    /** Four eyes: the operator is not the customer who asked. Then the request goes to the hub, or waits for {@link #send}. */
    Recall approve(String tenantId, String recallId, Operator operator, String note, String correlationId);

    Recall reject(String tenantId, String recallId, Operator operator, String reason, String correlationId);

    /** Sends an APPROVED case to the hub with the case id as key; a case already sent is returned unchanged. */
    Recall send(String tenantId, String recallId, String correlationId);

    /** The hub's answer, once per event id. False when the event is a repeat or matches no open case. */
    boolean onHubAnswer(String tenantId, String eventId, String paymentId, String hubRecallId, boolean accepted, String reasonCode,
                        Instant answeredAt, String correlationId);
}
