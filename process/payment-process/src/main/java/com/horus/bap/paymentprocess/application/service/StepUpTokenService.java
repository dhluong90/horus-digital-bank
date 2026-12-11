package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.StepUpTokens;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome;
import java.util.Map;

/**
 * Delivers the customer's step-up token to the {@code payment-order} instance that waits for it. This service never calls iam
 * and never reads the token's content (ADR-0010 SU-15): it checks that the order waits in PENDING_AUTH and sends the message.
 */
public class StepUpTokenService implements StepUpTokens {

    static final String PENDING_AUTH = "PENDING_AUTH";
    /** Upper bound of a token's length; iam's tokens are far shorter. */
    static final int MAX_TOKEN_LENGTH = 200;

    private final CaseStore cases;
    private final OrdersV2Gateway orders;
    private final ProcessMessageCorrelator correlator;
    private final String tokenPrefix;

    public StepUpTokenService(CaseStore cases, OrdersV2Gateway orders, ProcessMessageCorrelator correlator, String tokenPrefix) {
        this.cases = cases;
        this.orders = orders;
        this.correlator = correlator;
        this.tokenPrefix = tokenPrefix;
    }

    @Override
    public void submit(String tenantId, String customerId, String paymentId, String stepUpToken, String idempotencyKey) {
        cases.find(tenantId, paymentId).filter(c -> customerId == null || customerId.equals(c.customerId()))
                .orElseThrow(() -> new CaseNotFound(paymentId));
        if (stepUpToken == null || stepUpToken.isBlank() || stepUpToken.length() > MAX_TOKEN_LENGTH
                || !stepUpToken.startsWith(tokenPrefix)) {
            throw new StepUpRefusal(422, "STEP_UP_INVALID", "That is not a step-up token. Confirm it's you again.");
        }
        String status;
        try {
            status = orders.get(tenantId, paymentId).status();
        } catch (DownstreamUnavailableException e) {
            throw new StepUpRefusal(503, "STEP_UP_UNAVAILABLE", "Confirming is not available now. Try again shortly.");
        }
        if (!PENDING_AUTH.equals(status)) {
            throw notPending();
        }
        CorrelationOutcome outcome = correlator.correlate(tenantId, MESSAGE, paymentId, Map.of("stepUpToken", stepUpToken),
                idempotencyKey);
        if (outcome != CorrelationOutcome.DELIVERED) {
            throw notPending();
        }
    }

    private static StepUpRefusal notPending() {
        return new StepUpRefusal(409, "PAYMENT_NOT_PENDING", "This payment is not waiting for you to confirm it.");
    }
}
