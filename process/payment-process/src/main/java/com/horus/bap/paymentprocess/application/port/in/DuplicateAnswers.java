package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts.Prompt;
import java.util.Optional;

/** The customer's answer to the repeat warning of a payment that waits for it (#303). */
public interface DuplicateAnswers {

    /** The message the waiting {@code payment-order} instance catches, correlated on the payment id. */
    String MESSAGE = "payment.duplicate.answer";

    /**
     * Delivers the answer: true sends the payment on, false ends it without sending anything.
     *
     * @throws com.horus.bap.paymentprocess.application.service.CaseNotFound no such payment for this customer
     * @throws com.horus.bap.paymentprocess.application.service.DuplicateRefusal 409 PAYMENT_NOT_WAITING: no question is open (never asked,
     *         already answered, or the time to answer passed)
     */
    void submit(String tenantId, String customerId, String paymentId, boolean confirmed, String idempotencyKey);

    /** The open question of a payment of this customer, for the case read. */
    Optional<Prompt> waiting(String tenantId, String paymentId);
}
