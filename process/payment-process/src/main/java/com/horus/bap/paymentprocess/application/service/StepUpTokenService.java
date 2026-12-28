package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps;
import com.horus.bap.paymentprocess.application.port.in.StepUpTokens;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.time.Clock;
import java.time.Duration;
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
    private final StepUpTokenVault vault;
    private final Clock clock;
    private final Duration keep;
    private final StepUpRequirements requirements;
    private final StepUpStepsService.Windows windows;
    private final Duration listedFor;
    private final CoolingOffSteps devices;

    public StepUpTokenService(CaseStore cases, OrdersV2Gateway orders, ProcessMessageCorrelator correlator, String tokenPrefix,
                              StepUpTokenVault vault, Clock clock, Duration keep, StepUpRequirements requirements, Duration listedFor,
                              CoolingOffSteps devices, StepUpStepsService.Windows windows) {
        this.windows = windows;
        this.devices = devices;
        this.listedFor = listedFor;
        this.requirements = requirements;
        this.vault = vault;
        this.clock = clock;
        this.keep = keep;
        this.cases = cases;
        this.orders = orders;
        this.correlator = correlator;
        this.tokenPrefix = tokenPrefix;
    }

    @Override
    public void submit(String tenantId, String customerId, String paymentId, String stepUpToken, String deviceId, String idempotencyKey) {
        PaymentCase payment = cases.find(tenantId, paymentId).filter(c -> customerId == null || customerId.equals(c.customerId()))
                .orElseThrow(() -> new CaseNotFound(paymentId));
        if (stepUpToken == null || stepUpToken.isBlank() || stepUpToken.length() > MAX_TOKEN_LENGTH
                || !stepUpToken.startsWith(tokenPrefix)) {
            throw new StepUpRefusal(422, "STEP_UP_INVALID", "That is not a step-up token. Confirm it's you again.");
        }
        // The process looks at the time every few seconds; a confirmation that comes later than the time is refused at once (#716).
        if (requirements.confirmBy(tenantId, paymentId).filter(by -> !clock.instant().isBefore(by)).isPresent()) {
            throw notPending();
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
        requireDevice(tenantId, payment, deviceId);
        // The engine keeps message variables and job inputs; it gets a reference, never the token.
        String ref = vault.put(tenantId, paymentId, stepUpToken, clock.instant().plus(keep));
        CorrelationOutcome outcome;
        try {
            outcome = correlator.correlate(tenantId, MESSAGE, paymentId, Map.of("stepUpTokenRef", ref), idempotencyKey);
        } catch (RuntimeException e) {
            vault.discard(tenantId, ref);
            throw e;
        }
        if (outcome != CorrelationOutcome.DELIVERED) {
            vault.discard(tenantId, ref);
            throw notPending();
        }
    }

    /** A device bound a moment ago cannot confirm what the customer started on another one; the limits of a new device would not apply to it. */
    private void requireDevice(String tenantId, PaymentCase payment, String deviceId) {
        if (deviceId != null && !deviceId.isBlank() && deviceId.equals(payment.deviceId())) {
            return;
        }
        boolean allowed;
        try {
            allowed = devices.settled(tenantId, payment.customerId(), deviceId);
        } catch (DownstreamUnavailableException e) {
            throw new StepUpRefusal(503, "STEP_UP_UNAVAILABLE", "Confirming is not available now. Try again shortly.");
        }
        if (!allowed) {
            throw new StepUpRefusal(409, "DEVICE_NOT_ALLOWED_YET", "This device cannot confirm this payment yet. Use the device you started it on.");
        }
    }

    @Override
    public boolean awaitingConfirmation(String tenantId, String paymentId) {
        try {
            return PENDING_AUTH.equals(orders.get(tenantId, paymentId).status());
        } catch (RuntimeException e) { // a status read never fails because payments does not answer
            return false;
        }
    }

    @Override
    public java.util.Optional<StepUpRequirements.Requirement> requirement(String tenantId, String paymentId) {
        return requirements.find(tenantId, paymentId);
    }

    @Override
    public boolean stillToDecide(String tenantId, String paymentId, java.time.Instant createdAt) {
        return clock.instant().isBefore(createdAt.plus(windows.forTenant(tenantId, false))) && requirements.find(tenantId, paymentId).isEmpty();
    }

    @Override
    public java.util.List<StepUpRequirements.ToConfirm> toConfirm(String tenantId, String customerId, int limit) {
        var now = clock.instant();
        return requirements.findToConfirm(tenantId, customerId, now, now.minus(listedFor), limit);
    }

    private static StepUpRefusal notPending() {
        return new StepUpRefusal(409, "PAYMENT_NOT_PENDING", "This payment is not waiting for you to confirm it.");
    }
}
