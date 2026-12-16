package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.Recall;
import java.time.Instant;
import java.util.Optional;

/** Recall cases (#319, D-113). The customer is the maker; an operator, never the same identity, decides. */
public interface RecallUseCase {

    record Request(String tenantId, String partyId, String paymentId, String reason, String evidence, String key, String correlationId) {
    }

    /** Opens a case for a settled payment inside the window. The same key returns the same case. */
    Recall request(Request r);

    /** The customer's own case, or 404. */
    Recall get(String tenantId, String partyId, String recallId);

    Optional<Recall> latestForPayment(String tenantId, String partyId, String paymentId);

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
