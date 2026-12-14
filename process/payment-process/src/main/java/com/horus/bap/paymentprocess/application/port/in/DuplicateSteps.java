package com.horus.bap.paymentprocess.application.port.in;

import java.time.Instant;
import java.util.Map;

/**
 * The steps of {@code payment-order} that warn about a repeat payment (#303, rule set {@code pay-duplicate-check}): look for the
 * repeat, open the question, close it, and tell when the customer's time to answer has passed.
 */
public interface DuplicateSteps {

    /**
     * Looks for an earlier payment of the same customer to the same payee, for the same amount and type, inside the tenant's window.
     *
     * @return {@code duplicate} (false when the check is switched off or nothing matches) and, when true, the earlier payment:
     *         {@code earlierPaymentId}, {@code payeeNameMasked}, {@code amountMinor}, {@code currency}, {@code earlierCreatedAt}
     */
    Map<String, Object> find(String tenantId, String paymentId);

    /** Opens the question the customer is shown; returns {@code waitingSince}. */
    Map<String, Object> open(String tenantId, String paymentId, Map<String, Object> earlier);

    /** Closes the question as CONFIRMED, DECLINED or EXPIRED. */
    Map<String, Object> close(String tenantId, String paymentId, String state);

    /** The customer's time to answer ends at {@code waitingSince} plus the tenant's answer window. Calls nothing. */
    boolean windowPassed(String tenantId, Instant waitingSince);
}
