package com.horus.bap.paymentprocess.application.port.in;

import java.time.Instant;
import java.util.Map;

/**
 * The steps of {@code payment-order} that wait for the customer's step-up (#409, ADR-0010 SU-15 to SU-18). The process
 * never calls iam: it hands the token to {@code payments}, which spends it.
 */
public interface StepUpSteps {

    /**
     * {@code authKind} (STEP_UP or SIGNING) and the generic {@code reasonCode} come from the {@code pay-step-up} rule set and are
     * kept for the customer's sheet; an unknown or empty kind is stored as STEP_UP.
     */
    /** A payment for a later date needs no confirmation, so the customer is told at once that it waits for its day (D-122). */
    void notNeededAhead(String tenantId, String paymentId);

    /** @return outcome REQUESTED with {@code waitingSince} and the order's {@code validUntil} ("" when payments states none), or REFUSED with reasonCode and reasonMessage */
    Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId, String authKind, String reasonCode);

    /**
     * @return outcome SIGNED, or REFUSED with reasonCode (for example STEP_UP_INVALID: the order stays PENDING_AUTH and the
     *         customer may send another token until the window ends)
     */
    Map<String, Object> sign(String tenantId, String key, String paymentId, String stepUpTokenRef);

    /** Removes the stored token once payments has answered the sign. */
    void discardToken(String tenantId, String stepUpTokenRef);

    /**
     * Payments is the source of truth. @return outcome EXPIRED (also when payments already had the order EXPIRED), SIGNED when
     * payments already moved the order past PENDING_AUTH (the customer's token won the race), or REFUSED for any other state.
     * {@code attemptsExhausted} says the cause is the cap on refused signs rather than the window.
     */
    Map<String, Object> expire(String tenantId, String key, String paymentId, boolean attemptsExhausted);

    /**
     * The step-up wait ends at {@code min(validUntil, waitingSince + the tenant's window)}; {@code validUntil} may be null.
     * Calls nothing.
     */
    boolean windowPassed(String tenantId, Instant waitingSince, Instant validUntil);

    /** One more refused sign: {@code count} so far and whether the per-order cap is reached. Calls nothing. */
    Map<String, Object> countRefusal(int refusedSoFar);
}
