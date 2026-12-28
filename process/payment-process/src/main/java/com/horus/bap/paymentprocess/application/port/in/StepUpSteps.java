package com.horus.bap.paymentprocess.application.port.in;

import java.time.Instant;
import java.util.Map;

/**
 * The steps of {@code payment-order} that wait for the customer's step-up (#409, ADR-0010 SU-15 to SU-18). The process
 * never calls iam: it hands the token to {@code payments}, which spends it.
 */
public interface StepUpSteps {

    /**
     * What the customer is asked for, and what bounds the wait (#716).
     *
     * @param authKind      STEP_UP or SIGNING, from the {@code pay-step-up} rule set; an unknown or empty kind is stored as STEP_UP
     * @param reasonCode    the generic reason of that rule set, kept for the customer's sheet
     * @param reservationId the limit reservation the order keeps while it waits, or null
     * @param proxyLookupId the name check the payment was made with, or null
     * @param released      whether the payment comes back to a customer who may have closed the app, so the longer wait applies
     */
    record Ask(String authKind, String reasonCode, String reservationId, String proxyLookupId, boolean released) {
    }

    /**
     * Asks the customer to confirm. The wait ends at {@code confirmBy}: the tenant's window from now, or earlier when the rate or the name
     * check of the payment ends first; {@code lapseCode} then says which (FX_QUOTE_EXPIRED, PROXY_LOOKUP_EXPIRED), else it is "".
     *
     * @return outcome REQUESTED with {@code waitingSince}, {@code validUntil} ("" when payments states none), {@code confirmBy} and
     *         {@code lapseCode}, or REFUSED with reasonCode and reasonMessage
     */
    Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId, Ask ask);

    /** A payment for a later date needs no confirmation, so the customer is told at once that it waits for its day (D-122). */
    void notNeededAhead(String tenantId, String paymentId);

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
     * {@code attemptsExhausted} says the cause is the cap on refused signs rather than the window; {@code lapseCode} (or null) is the
     * reason when the wait ended with the rate or the name check. {@code notConfirmed} is true for every end by time.
     */
    Map<String, Object> expire(String tenantId, String key, String paymentId, boolean attemptsExhausted, String lapseCode);

    /**
     * The step-up wait ends at {@code min(validUntil, waitingSince + the tenant's window)}; {@code validUntil} may be null.
     * Calls nothing. Only for a payment that began to wait before {@code confirmBy} was kept (#716).
     */
    boolean windowPassed(String tenantId, Instant waitingSince, Instant validUntil);

    /** Whether {@code confirmBy} has passed. Calls nothing. */
    boolean passed(Instant confirmBy);

    /** One more refused sign: {@code count} so far and whether the per-order cap is reached. Calls nothing. */
    Map<String, Object> countRefusal(int refusedSoFar);
}
