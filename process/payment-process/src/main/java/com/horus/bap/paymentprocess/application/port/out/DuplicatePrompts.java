package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Optional;

/**
 * The repeat warning a payment is waiting on (#303): what the customer is shown (their own earlier payment, payee masked) and whether
 * the question is still open. Holds no rule row, window or threshold.
 */
public interface DuplicatePrompts {

    String WAITING = "WAITING";
    String CONFIRMED = "CONFIRMED";
    String DECLINED = "DECLINED";
    String EXPIRED = "EXPIRED";

    record Prompt(String earlierPaymentId, String payeeNameMasked, Money amount, Instant earlierCreatedAt, Instant waitingSince) {
    }

    /** Opens the question of a payment; a repeat for the same payment replaces it (a retried step). */
    void open(String tenantId, String paymentId, Prompt prompt, String actor);

    /** The open question of a payment, if it is still waiting. */
    Optional<Prompt> waiting(String tenantId, String paymentId);

    /**
     * Closes the open question with the final state; false when there was none open. The immutable audit event (who: {@code actor}) is
     * written in the same statement as the change.
     */
    boolean close(String tenantId, String paymentId, String state, String actor);
}
