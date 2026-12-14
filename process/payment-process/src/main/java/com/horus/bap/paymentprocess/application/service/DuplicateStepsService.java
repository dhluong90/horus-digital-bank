package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.DuplicateAnswers;
import com.horus.bap.paymentprocess.application.port.in.DuplicateSteps;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DuplicateLookup;
import com.horus.bap.paymentprocess.application.port.out.DuplicateLookup.Earlier;
import com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts;
import com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts.Prompt;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome;
import com.horus.bap.commons.money.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The repeat warning of {@code payment-order}: look, ask, close, and carry the customer's answer to the waiting process (#303). */
public class DuplicateStepsService implements DuplicateSteps, DuplicateAnswers {

    /** What a bank profile says about the check, per tenant. */
    public interface Policy {
        boolean enabled(String tenantId);

        /** How long the customer has to answer before the payment ends without being sent. */
        Duration answerTimeout(String tenantId);
    }

    /** Actor of the audit events the process writes by itself. */
    public static final String SYSTEM_ACTOR = "system:payment-process";
    public static final String TIMER_ACTOR = "system:answer-timeout";

    public static final String NOT_WAITING = "PAYMENT_NOT_WAITING";

    private final DuplicateLookup lookup;
    private final DuplicatePrompts prompts;
    private final CaseStore cases;
    private final ProcessMessageCorrelator correlator;
    private final Policy policy;
    private final Clock clock;

    public DuplicateStepsService(DuplicateLookup lookup, DuplicatePrompts prompts, CaseStore cases, ProcessMessageCorrelator correlator,
                                 Policy policy, Clock clock) {
        this.lookup = lookup;
        this.prompts = prompts;
        this.cases = cases;
        this.correlator = correlator;
        this.policy = policy;
        this.clock = clock;
    }

    @Override
    public Map<String, Object> find(String tenantId, String paymentId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Optional<Earlier> earlier = policy.enabled(tenantId) ? lookup.find(tenantId, paymentId) : Optional.empty();
        out.put("duplicate", earlier.isPresent());
        earlier.ifPresent(e -> {
            out.put("earlierPaymentId", e.paymentId());
            out.put("payeeNameMasked", e.payeeNameMasked() == null ? "" : e.payeeNameMasked());
            out.put("amountMinor", e.amount().minorUnits());
            out.put("currency", e.amount().currency().getCurrencyCode());
            out.put("earlierCreatedAt", e.createdAt().toString());
        });
        return out;
    }

    @Override
    public Map<String, Object> open(String tenantId, String paymentId, Map<String, Object> earlier) {
        Instant now = clock.instant();
        prompts.open(tenantId, paymentId, new Prompt(String.valueOf(earlier.get("earlierPaymentId")),
                earlier.get("payeeNameMasked") == null ? "" : earlier.get("payeeNameMasked").toString(),
                Money.ofMinor(String.valueOf(earlier.get("currency")), ((Number) earlier.get("amountMinor")).longValue()),
                Instant.parse(String.valueOf(earlier.get("earlierCreatedAt"))), now), SYSTEM_ACTOR);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("waitingSince", now.toString());
        return out;
    }

    @Override
    public Map<String, Object> close(String tenantId, String paymentId, String state, String actor) {
        String finalState = DuplicatePrompts.CONFIRMED.equals(state) || DuplicatePrompts.DECLINED.equals(state) ? state
                : DuplicatePrompts.EXPIRED;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", finalState);
        out.put("closed", prompts.close(tenantId, paymentId, finalState, actor == null || actor.isBlank() ? SYSTEM_ACTOR : actor));
        return out;
    }

    @Override
    public boolean windowPassed(String tenantId, Instant waitingSince) {
        return waitingSince != null && !clock.instant().isBefore(waitingSince.plus(policy.answerTimeout(tenantId)));
    }

    @Override
    public void submit(String tenantId, String customerId, String paymentId, boolean confirmed, String idempotencyKey) {
        cases.find(tenantId, paymentId).filter(c -> customerId == null || customerId.equals(c.customerId()))
                .orElseThrow(() -> new CaseNotFound(paymentId));
        if (prompts.waiting(tenantId, paymentId).isEmpty()) {
            throw notWaiting();
        }
        CorrelationOutcome outcome = correlator.correlate(tenantId, MESSAGE, paymentId,
                Map.of("answer", confirmed ? DuplicatePrompts.CONFIRMED : DuplicatePrompts.DECLINED, "answeredBy", String.valueOf(customerId)), idempotencyKey);
        if (outcome != CorrelationOutcome.DELIVERED) {
            throw notWaiting();
        }
    }

    @Override
    public Optional<Prompt> waiting(String tenantId, String paymentId) {
        return prompts.waiting(tenantId, paymentId);
    }

    private static DuplicateRefusal notWaiting() {
        return new DuplicateRefusal(409, NOT_WAITING, "This payment is not waiting for your answer.");
    }
}
