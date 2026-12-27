package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.StepUpSteps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Outcome;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refusal;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.Requirement;
import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Step-up wait of the payment order: request, sign with the customer's token, expire (#409). */
public class StepUpStepsService implements StepUpSteps {

    /** The one reason the customer ever sees for a confirmation; the rule row that asked stays in the decision log. */
    public static final String GENERIC_REASON = "CONFIRMATION_REQUIRED";
    public static final String STEP_UP_EXPIRED = "STEP_UP_EXPIRED";
    /** Payments has no state for "too many guesses"; the order is expired, with this reason in the case. */
    public static final String STEP_UP_ATTEMPTS_EXCEEDED = "STEP_UP_ATTEMPTS_EXCEEDED";

    /** The step-up window of a tenant. */
    @FunctionalInterface
    public interface Windows {
        Duration forTenant(String tenantId);
    }

    private final OrdersV2Gateway orders;
    private final Windows windows;
    private final Clock clock;
    private final int maxRefusedSigns;
    private final StepUpTokenVault vault;
    private final StepUpRequirements requirements;

    public StepUpStepsService(OrdersV2Gateway orders, Windows windows, Clock clock, int maxRefusedSigns, StepUpTokenVault vault,
                              StepUpRequirements requirements) {
        this.vault = vault;
        this.requirements = requirements;
        this.orders = orders;
        this.windows = windows;
        this.clock = clock;
        this.maxRefusedSigns = maxRefusedSigns;
    }

    @Override
    public void notNeededAhead(String tenantId, String paymentId) {
        requirements.notNeeded(tenantId, paymentId);
    }

    @Override
    public Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId, String authKind, String reasonCode) {
        Outcome outcome = orders.requestAuthorisation(tenantId, key, paymentId);
        if (outcome instanceof Done) {
            String kind = Requirement.SIGNING.equals(authKind) ? Requirement.SIGNING : Requirement.STEP_UP;
            requirements.record(tenantId, paymentId, new Requirement(kind, reasonCode == null || reasonCode.isBlank() ? GENERIC_REASON : reasonCode));
        }
        Map<String, Object> out = result(outcome, "REQUESTED");
        out.put("waitingSince", clock.instant().toString());
        out.put("validUntil", outcome instanceof Done d && d.order().validUntil() != null ? d.order().validUntil().toString() : "");
        return out;
    }

    @Override
    public Map<String, Object> sign(String tenantId, String key, String paymentId, String stepUpTokenRef) {
        var token = vault.find(tenantId, stepUpTokenRef);
        if (token.isEmpty()) { // kept too long or already removed: nothing to spend
            return result(new Refused(new Refusal("STEP_UP_INVALID", "The confirmation is no longer valid.")), "SIGNED");
        }
        return result(orders.sign(tenantId, key, paymentId, token.get()), "SIGNED");
    }

    @Override
    public void discardToken(String tenantId, String stepUpTokenRef) {
        if (stepUpTokenRef != null) {
            vault.discard(tenantId, stepUpTokenRef);
        }
    }

    @Override
    public Map<String, Object> expire(String tenantId, String key, String paymentId, boolean attemptsExhausted) {
        Outcome outcome = orders.expire(tenantId, key, paymentId);
        Map<String, Object> out = result(outcome, "EXPIRED");
        if (outcome instanceof Refused) {
            // Payments disagrees with the process; payments wins. A signed order carries on, an expired one ends as expired.
            String status = orders.get(tenantId, paymentId).status();
            if ("EXPIRED".equals(status)) {
                out = result(new Done(null), "EXPIRED");
            } else if (!"PENDING_AUTH".equals(status) && !"REJECTED".equals(status) && !"BLOCKED".equals(status)
                    && !"FAILED".equals(status) && !"INITIATED".equals(status)) {
                return result(new Done(null), "SIGNED");
            }
        }
        if ("EXPIRED".equals(out.get("outcome"))) {
            out.put("reasonCode", attemptsExhausted ? STEP_UP_ATTEMPTS_EXCEEDED : STEP_UP_EXPIRED);
            out.put("reasonMessage", attemptsExhausted ? "Too many step-up tokens were refused. The payment has expired."
                    : "The payment was not confirmed in time and has expired.");
        }
        return out;
    }

    @Override
    public boolean windowPassed(String tenantId, Instant waitingSince, Instant validUntil) {
        if (waitingSince == null) {
            return false;
        }
        Instant end = waitingSince.plus(windows.forTenant(tenantId));
        if (validUntil != null && validUntil.isBefore(end)) {
            end = validUntil;
        }
        return !clock.instant().isBefore(end);
    }

    @Override
    public Map<String, Object> countRefusal(int refusedSoFar) {
        int count = refusedSoFar + 1;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", count);
        m.put("exhausted", count >= maxRefusedSigns);
        return m;
    }

    private static Map<String, Object> result(Outcome outcome, String done) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (outcome) {
            case Done d -> {
                m.put("outcome", done);
                m.put("reasonCode", "");
                m.put("reasonMessage", "");
            }
            case Refused r -> {
                m.put("outcome", "REFUSED");
                m.put("reasonCode", r.refusal().code());
                m.put("reasonMessage", r.refusal().message() == null ? r.refusal().code() : r.refusal().message());
            }
        }
        return m;
    }
}
