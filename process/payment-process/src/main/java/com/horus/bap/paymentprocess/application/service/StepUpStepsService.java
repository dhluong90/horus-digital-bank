package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.StepUpSteps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Outcome;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refusal;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.End;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.Requirement;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import com.horus.bap.paymentprocess.domain.model.OverseasRefusals;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Step-up wait of the payment order: request, sign with the customer's token, expire (#409). */
public class StepUpStepsService implements StepUpSteps {

    /** The one reason the customer ever sees for a confirmation; the rule row that asked stays in the decision log. */
    public static final String GENERIC_REASON = "CONFIRMATION_REQUIRED";
    public static final String STEP_UP_EXPIRED = "STEP_UP_EXPIRED";
    /** Payments has no state for "too many guesses"; the order is expired, with this reason in the case. */
    public static final String STEP_UP_ATTEMPTS_EXCEEDED = "STEP_UP_ATTEMPTS_EXCEEDED";

    /** The two reasons a wait can end earlier than its window: the accepted rate, or the check of the receiver's name (#716). */
    static final String RATE_ENDED = "FX_QUOTE_EXPIRED";
    static final String NAME_CHECK_ENDED = NameCheckValidity.ENDED;

    /** How long a tenant's customer has to confirm; {@code released} picks the longer wait of a payment that comes back to them. */
    @FunctionalInterface
    public interface Windows {
        Duration forTenant(String tenantId, boolean released);
    }

    /** Refusals after which the process still waits, or asks payments how the order ended. */
    private static final Set<String> STILL_WAITING = Set.of("STEP_UP_INVALID", "PAYMENT_STATE_CONFLICT");

    private final OrdersV2Gateway orders;
    private final Windows windows;
    private final Clock clock;
    private final int maxRefusedSigns;
    private final StepUpTokenVault vault;
    private final StepUpRequirements requirements;
    private final NameCheckValidity nameCheck;
    private final Duration sendMargin;

    public StepUpStepsService(OrdersV2Gateway orders, Windows windows, Clock clock, int maxRefusedSigns, StepUpTokenVault vault,
                              StepUpRequirements requirements, NameCheckValidity nameCheck, Duration sendMargin) {
        this.nameCheck = nameCheck;
        this.sendMargin = sendMargin;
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
    public Map<String, Object> requestAuthorisation(String tenantId, String key, String paymentId, Ask ask) {
        // Read before the order moves, so an outage here leaves nothing half done.
        Instant lookupEnd = nameCheck.end(tenantId, ask.proxyLookupId()).orElse(null);
        Outcome outcome = orders.requestAuthorisation(tenantId, key, paymentId, ask.reservationId());
        Map<String, Object> out = result(outcome, "REQUESTED");
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        out.put("waitingSince", now.toString());
        out.put("validUntil", "");
        out.put("confirmBy", "");
        out.put("lapseCode", "");
        if (outcome instanceof Done d) {
            Instant rateEnd = d.order().validUntil();
            Instant lastForRate = lastConfirmation(rateEnd);
            Instant lastForLookup = lastConfirmation(lookupEnd);
            Instant confirmBy = earliest(earliest(now.plus(windows.forTenant(tenantId, ask.released())), lastForRate), lastForLookup);
            String kind = Requirement.SIGNING.equals(ask.authKind()) ? Requirement.SIGNING : Requirement.STEP_UP;
            String reason = ask.reasonCode() == null || ask.reasonCode().isBlank() ? GENERIC_REASON : ask.reasonCode();
            confirmBy = requirements.open(tenantId, paymentId, new Requirement(kind, reason), confirmBy);
            out.put("validUntil", rateEnd == null ? "" : rateEnd.toString());
            out.put("confirmBy", confirmBy.toString());
            out.put("lapseCode", confirmBy.equals(lastForRate) ? RATE_ENDED : confirmBy.equals(lastForLookup) ? NAME_CHECK_ENDED : "");
        }
        return out;
    }

    /** The last moment a confirmation still leaves time to send before {@code end}. */
    private Instant lastConfirmation(Instant end) {
        return end == null ? null : end.minus(sendMargin).truncatedTo(ChronoUnit.MILLIS);
    }

    private static Instant earliest(Instant a, Instant b) {
        return b == null || a.isBefore(b) ? a : b;
    }

    @Override
    public Map<String, Object> sign(String tenantId, String key, String paymentId, String stepUpTokenRef) {
        var token = vault.find(tenantId, stepUpTokenRef);
        if (token.isEmpty()) { // kept too long or already removed: nothing to spend
            return result(new Refused(new Refusal("STEP_UP_INVALID", "The confirmation is no longer valid.")), "SIGNED");
        }
        Outcome outcome = orders.sign(tenantId, key, paymentId, token.get());
        if (outcome instanceof Done) {
            requirements.close(tenantId, paymentId, End.CONFIRMED);
        } else if (outcome instanceof Refused r && !STILL_WAITING.contains(r.refusal().code())) {
            requirements.close(tenantId, paymentId, End.ENDED); // the case goes to a person; the customer can no longer confirm it
        }
        return result(outcome, "SIGNED");
    }

    @Override
    public void discardToken(String tenantId, String stepUpTokenRef) {
        if (stepUpTokenRef != null) {
            vault.discard(tenantId, stepUpTokenRef);
        }
    }

    @Override
    public Map<String, Object> expire(String tenantId, String key, String paymentId, boolean attemptsExhausted, String lapseCode) {
        Outcome outcome = orders.expire(tenantId, key, paymentId);
        Map<String, Object> out = result(outcome, "EXPIRED");
        if (outcome instanceof Refused) {
            // Payments disagrees with the process; payments wins. A signed order carries on, an expired one ends as expired.
            String status = orders.get(tenantId, paymentId).status();
            if ("EXPIRED".equals(status)) {
                out = result(new Done(null), "EXPIRED");
            } else if (!"PENDING_AUTH".equals(status) && !"REJECTED".equals(status) && !"BLOCKED".equals(status)
                    && !"FAILED".equals(status) && !"INITIATED".equals(status)) {
                requirements.close(tenantId, paymentId, End.CONFIRMED);
                Map<String, Object> signed = result(new Done(null), "SIGNED");
                signed.put("notConfirmed", false);
                return signed;
            }
        }
        if ("EXPIRED".equals(out.get("outcome"))) {
            requirements.close(tenantId, paymentId, attemptsExhausted ? End.ENDED : End.NOT_CONFIRMED);
            String code = attemptsExhausted ? STEP_UP_ATTEMPTS_EXCEEDED : lapseCode == null ? STEP_UP_EXPIRED : lapseCode;
            out.put("reasonCode", code);
            out.put("reasonMessage", wording(code));
        }
        out.put("notConfirmed", "EXPIRED".equals(out.get("outcome")) && !attemptsExhausted);
        return out;
    }

    private static String wording(String code) {
        return switch (code) {
            case STEP_UP_ATTEMPTS_EXCEEDED -> "Too many step-up tokens were refused. The payment has expired.";
            case NAME_CHECK_ENDED -> NameCheckValidity.ENDED_WORDING;
            case STEP_UP_EXPIRED -> "The payment was not confirmed in time and has expired.";
            default -> OverseasRefusals.wording(code).orElse(code);
        };
    }

    @Override
    public boolean passed(Instant confirmBy) {
        return !clock.instant().isBefore(confirmBy);
    }

    @Override
    public boolean windowPassed(String tenantId, Instant waitingSince, Instant validUntil) {
        if (waitingSince == null) {
            return false;
        }
        Instant end = waitingSince.plus(windows.forTenant(tenantId, false));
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
