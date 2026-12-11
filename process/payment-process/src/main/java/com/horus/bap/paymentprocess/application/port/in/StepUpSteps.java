package com.horus.bap.paymentprocess.application.port.in;

import java.time.Instant;
import java.util.Map;

/**
 * The steps of {@code payment-order} that wait for the customer's step-up (#409, ADR-0010 SU-15 to SU-18). The process
 * never calls iam: it hands the token to {@code payments}, which spends it.
 */
public interface StepUpSteps {

    /** @return outcome REQUESTED with {@code waitingSince}, or REFUSED with reasonCode and reasonMessage */
    Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId);

    /**
     * @return outcome SIGNED, or REFUSED with reasonCode (for example STEP_UP_INVALID: the order stays PENDING_AUTH and the
     *         customer may send another token until the window ends)
     */
    Map<String, Object> sign(String tenantId, String key, String paymentId, String stepUpToken);

    /** @return outcome EXPIRED, or REFUSED when the order is no longer in PENDING_AUTH */
    Map<String, Object> expire(String tenantId, String key, String paymentId);

    /** Whether the tenant's step-up window has passed since {@code waitingSince}. Calls nothing. */
    boolean windowPassed(String tenantId, Instant waitingSince);
}
