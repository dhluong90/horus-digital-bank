package com.horus.bap.paymentprocess.application.port.in;

/** The customer's step-up token for a payment waiting in PENDING_AUTH (#409). */
public interface StepUpTokens {

    /** The message the waiting {@code payment-order} instance catches, correlated on the payment id. */
    String MESSAGE = "payment.step-up.token";

    /**
     * Hands the token to the waiting process. The token is not checked here: the process passes it to {@code payments}, which
     * spends it at iam. A refused or unusable token is not reported back to this call; the order stays in PENDING_AUTH.
     *
     * @param deviceId the device the customer confirms on, as their verified token names it; null when it names none. The device that started
     *                 the payment may confirm it; any other one only when its cooling-off is over, and none named counts as a new one (#716)
     * @throws com.horus.bap.paymentprocess.application.service.CaseNotFound            no such payment for this customer
     * @throws com.horus.bap.paymentprocess.application.service.StepUpRefusal 409 PAYMENT_NOT_PENDING or DEVICE_NOT_ALLOWED_YET, 422 STEP_UP_INVALID
     *                                                                         (not a token), 503 STEP_UP_UNAVAILABLE
     */
    void submit(String tenantId, String customerId, String paymentId, String stepUpToken, String deviceId, String idempotencyKey);

    /**
     * Whether payments holds the order in PENDING_AUTH, so the customer is asked to confirm. A payments outage answers false:
     * the case then reads as PENDING and the next read tells.
     */
    boolean awaitingConfirmation(String tenantId, String paymentId);

    /**
     * The customer's own payments that wait for them to confirm, then those not confirmed in time while the bank still lists them (#716);
     * at most {@code limit} of each.
     */
    java.util.List<com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.ToConfirm> toConfirm(String tenantId, String customerId,
                                                                                                             int limit);

    /** What the waiting customer is asked for: step-up or signing, with the generic reason code. Empty when nothing was recorded. */
    java.util.Optional<com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.Requirement> requirement(String tenantId, String paymentId);

    /**
     * Whether it is not known yet if a payment for a later date has to be confirmed (D-122). Until then the customer is not told that it
     * waits for its day. The answer is kept a moment after the payment is made; past the time to confirm it is no longer waited for.
     */
    boolean stillToDecide(String tenantId, String paymentId, java.time.Instant createdAt);
}
