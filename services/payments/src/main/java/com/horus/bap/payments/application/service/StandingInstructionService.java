package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.FirstPayments;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads and changes standing instructions. Each change, its audit row and its event commit together (outbox). */
public class StandingInstructionService implements StandingInstructionUseCase {

    private final StandingInstructionStore store;
    private final FirstPayments firstPayments;
    private final EventPublisher events;
    private final Transactions tx;
    private final BusinessCalendar calendar;
    private final Clock clock;
    private final ZoneId businessZone;
    private final int catchUpDays;
    private final Duration referenceRetention;
    private final BillReferenceProtector references;
    private final CustomerStepUp stepUp;
    private final String raiseAction;
    private final PlanAlerts alerts;

    /** What a customer must be told about, whatever their alert settings (D-122): carried on the event for the notification service. */
    static final String MANDATORY_ALERT = "MANDATORY";

    /** Audit action: a skip of the first payment on its own day, while it still waited for the customer's code. {@link PlanAlerts} reads it. */
    static final String SKIP_ASKED_AFTER_START = "SKIP_ASKED_AFTER_START";

    private static final Logger LOG = LoggerFactory.getLogger(StandingInstructionService.class);

    /**
     * @param catchUpDays        an occurrence still due within this many days of its run day is paid late; an older one is marked missed
     * @param referenceRetention how long a stopped or completed plan may keep its sealed bill reference before the sweep deletes it
     */
    public StandingInstructionService(StandingInstructionStore store, FirstPayments firstPayments, EventPublisher events, Transactions tx, BusinessCalendar calendar,
                                      Clock clock, ZoneId businessZone, int catchUpDays, Duration referenceRetention,
                                      BillReferenceProtector references, CustomerStepUp stepUp, String raiseAction, PlanAlerts alerts) {
        this.firstPayments = firstPayments;
        this.alerts = alerts;
        this.stepUp = stepUp;
        this.raiseAction = raiseAction;
        this.catchUpDays = catchUpDays;
        this.referenceRetention = referenceRetention;
        this.references = references;
        this.store = store;
        this.events = events;
        this.tx = tx;
        this.calendar = calendar;
        this.clock = clock;
        this.businessZone = businessZone;
    }

    @Override
    public StandingInstruction get(String tenantId, String instructionId, String partyId) {
        return store.find(tenantId, instructionId).filter(i -> i.partyId().equals(partyId)).orElseThrow(StandingInstructionService::notFound);
    }

    @Override
    public Optional<LastDue> lastDue(StandingInstruction plan) {
        return due(plan, plan.nextOccurrence() - 1);
    }

    @Override
    public Optional<LastDue> due(StandingInstruction plan, int occurrence) {
        return new AnnouncedPayments(store, calendar, catchUpDays).find(plan, occurrence, clock.instant().atZone(businessZone).toLocalDate());
    }

    @Override
    public List<StandingInstruction> list(String tenantId, String partyId, int limit) {
        return store.listByParty(tenantId, partyId, limit);
    }

    @Override
    public List<StandingInstruction> asShown(String tenantId, List<StandingInstruction> plans) {
        Map<String, LocalDate> waiting = store.firstWaiting(tenantId, plans.stream().map(StandingInstruction::instructionId).toList(),
                businessZone);
        return plans.stream().map(p -> waiting.containsKey(p.instructionId()) ? p.waitingForFirst(waiting.get(p.instructionId())) : p).toList();
    }

    private static StandingInstruction shown(StandingInstruction plan, Optional<PaymentOrderV2> first) {
        return first.map(o -> plan.waitingForFirst(o.requestedExecutionDate())).orElse(plan);
    }

    @Override
    public Changed skip(String tenantId, String instructionId, String partyId, Integer occurrence, String correlationId) {
        get(tenantId, instructionId, partyId); // another customer's plan is not found before anything is locked
        return tx.inTransaction(() -> {
            Optional<PaymentOrderV2> first = firstPayments.waiting(tenantId, instructionId, true); // the order, then the plan
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            StandingInstruction seen = shown(s, first);
            if (occurrence != null && occurrence < seen.nextOccurrence()) {
                // It has started and goes on, or an earlier call skipped it: the next one is not touched.
                noteSkipOfUnconfirmed(tenantId, instructionId, partyId, occurrence);
                return new Changed(s, store.audited(tenantId, instructionId, "SKIPPED", "occurrence " + occurrence) ? occurrence : null);
            }
            requireActive(seen);
            first.ifPresent(StandingInstructionService::requireConfirmed);
            if (occurrence != null && occurrence > seen.nextOccurrence()) {
                throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "That payment is not the next one.");
            }
            Instant now = clock.instant();
            int skipped = seen.nextOccurrence();
            StandingInstruction next = s;
            if (first.isPresent()) { // the stored plan is already at the payment after it
                firstPayments.end(first.get(), correlationId);
                store.audit(tenantId, instructionId, "SKIPPED", "customer:" + partyId, "occurrence " + skipped, now);
            } else {
                next = s.afterOccurrence(calendar, now);
                store.update(next, "SKIPPED", "customer:" + partyId, "occurrence " + skipped, now);
            }
            events.standingInstructionChanged("payments.standing-instruction.skipped.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(next, Map.of("skippedOccurrence", skipped, "customerAlert", MANDATORY_ALERT)));
            alerts.skipped(next, skipped, correlationId);
            store.purgeReferenceWhenDone(tenantId, instructionId); // nothing is left to pay: the sealed reference goes with the plan
            return new Changed(next, skipped);
        });
    }

    /** Its day came while it waits for the customer's code. It still ends by itself, and then the customer is told that the plan was
     * not set up instead of that the payment was not sent. */
    private void noteSkipOfUnconfirmed(String tenantId, String instructionId, String partyId, int occurrence) {
        String detail = "occurrence " + occurrence;
        if (occurrence == 1 && !store.audited(tenantId, instructionId, SKIP_ASKED_AFTER_START, detail)
                && firstPayments.waitsForConfirmation(tenantId, instructionId)) {
            store.audit(tenantId, instructionId, SKIP_ASKED_AFTER_START, "customer:" + partyId, detail, clock.instant());
        }
    }

    @Override
    public Changed stop(String tenantId, String instructionId, String partyId, String correlationId) {
        get(tenantId, instructionId, partyId);
        return tx.inTransaction(() -> {
            Optional<PaymentOrderV2> first = firstPayments.waiting(tenantId, instructionId, true); // the order, then the plan
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            if (first.isEmpty() && s.status() == StandingInstruction.Status.STOPPED) {
                return new Changed(s, null);
            }
            requireActive(shown(s, first));
            Instant now = clock.instant();
            StandingInstruction stopped = s.stopped(now);
            store.update(stopped, "STOPPED", "customer:" + partyId, first.isPresent() ? "with occurrence 1, which had not started" : null, now);
            first.ifPresent(o -> firstPayments.end(o, correlationId)); // after the plan, so its end is known as the customer's
            store.purgeReference(tenantId, instructionId);
            events.standingInstructionChanged("payments.standing-instruction.stopped.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(stopped, Map.of("customerAlert", MANDATORY_ALERT)));
            alerts.stopped(stopped, correlationId);
            return new Changed(stopped, first.isPresent() ? 1 : null);
        });
    }

    private static void requireActive(StandingInstruction plan) {
        if (!plan.active()) {
            throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "The repeating payment is " + plan.status() + ", not ACTIVE.");
        }
    }

    /** The approval of the first payment is the plan's (D-122): without it nothing later could be paid, so the customer confirms or stops. */
    private static void requireConfirmed(PaymentOrderV2 first) {
        if (first.status() == OrderStateV2.PENDING_AUTH) {
            throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "The first payment still waits for the customer's confirmation.");
        }
    }

    @Override
    public StandingInstruction changeAmount(String tenantId, String instructionId, String partyId, Money amount, String stepUpToken,
                                            String idempotencyKey, String correlationId) {
        StandingInstruction seen = get(tenantId, instructionId, partyId);
        if (!seen.amount().currency().equals(amount.currency())) {
            throw ProblemException.validation("amount.currency", "must be " + seen.amount().currency().getCurrencyCode()
                    + "; a plan in another currency is a new plan");
        }
        Optional<PaymentOrderV2> waiting = firstPayments.waiting(tenantId, instructionId, false);
        requireActive(shown(seen, waiting));
        waiting.ifPresent(StandingInstructionService::requireConfirmed); // before the customer's token is spent
        boolean raise = amount.minorUnits() > seen.amount().minorUnits();
        CustomerStepUp.Consumed proof = null;
        if (raise) { // a lower amount needs no step-up (it is audited); every raise does (D-122)
            proof = spend(tenantId, partyId, instructionId, amount, stepUpToken, idempotencyKey);
        }
        CustomerStepUp.Consumed used = proof;
        return tx.inTransaction(() -> {
            Optional<PaymentOrderV2> first = firstPayments.waiting(tenantId, instructionId, true); // the order, then the plan
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            requireActive(shown(s, first));
            first.ifPresent(StandingInstructionService::requireConfirmed);
            if (s.amount().minorUnits() == amount.minorUnits()) {
                return s; // the same amount again changes nothing
            }
            Instant now = clock.instant();
            if (used != null && !store.useStepUp(tenantId, used.authorisationRef(), instructionId, now)) {
                throw stepUpInvalid();
            }
            boolean up = amount.minorUnits() > s.amount().minorUnits();
            if (up && used == null) { // a parallel lowering made this a raise after the unlocked read (D-122)
                throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required", "Confirm it's you first, then repeat the request.");
            }
            StandingInstruction changed = s.withAmount(amount, now);
            String detail = "from " + s.amount().minorUnits() + " to " + amount.minorUnits() + " " + amount.currency().getCurrencyCode()
                    + " (minor units); " + (used == null ? "no step-up" : "step-up " + used.authorisationRef());
            store.updateAmount(changed, up ? "AMOUNT_RAISED" : "AMOUNT_LOWERED", "customer:" + partyId, detail, now);
            first.ifPresent(o -> firstPayments.changeAmount(o, amount, used));
            events.standingInstructionChanged("payments.standing-instruction.amount-changed.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(shown(changed, first), Map.of("previousAmountMinor", s.amount().minorUnits(), "customerAlert",
                            MANDATORY_ALERT)));
            return changed;
        });
    }

    private CustomerStepUp.Consumed spend(String tenantId, String partyId, String instructionId, Money amount, String token, String key) {
        if (token == null || token.isBlank()) {
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required", "Confirm it's you first, then repeat the request.");
        }
        Map<String, String> binding = new LinkedHashMap<>();
        binding.put("instructionId", instructionId);
        binding.put("currency", amount.currency().getCurrencyCode());
        binding.put("amountMinor", Long.toString(amount.minorUnits()));
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, partyId, "pay-plan-" + digest(tenantId, partyId, instructionId, key), token, raiseAction, binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("plan {} amount not changed: iam step-up unavailable ({})", instructionId, e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing changed. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("plan {} amount not changed: iam refused the step-up ({})", instructionId, r.code());
                throw stepUpInvalid();
            }
        };
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not approve this change. Ask the customer to confirm again.");
    }

    private static String digest(String... parts) {
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(String.join("|", parts).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int announceDue(int batch) {
        Instant start = clock.instant();
        LocalDate today = start.atZone(businessZone).toLocalDate();
        LocalDate oldest = today.minusDays(catchUpDays);
        return tx.inTransaction(() -> {
            int announced = 0;
            for (StandingInstruction claimed : store.claimDue(today, batch)) {
                StandingInstruction s = claimed;
                // Catch-up after an outage: an occurrence overdue by more than catchUpDays is marked missed, never paid late.
                while (s.active() && s.nextRun() != null && s.nextRun().isBefore(oldest)) {
                    s = miss(s, "OUTAGE_PAST_CATCH_UP", "system:standing-instructions", clock.instant());
                }
                if (!s.active() || s.nextRun() == null || s.nextRun().isAfter(today)) {
                    continue;
                }
                Instant now = clock.instant();
                int occurrence = s.nextOccurrence();
                if (!calendar.covers(s.nextRun())) {
                    LOG.warn("standing instruction {} runs on {}, past the end of the holiday list: holidays there are not known",
                            s.instructionId(), s.nextRun());
                }
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("occurrence", occurrence);
                extra.put("executionDate", s.nextRun().toString());
                extra.put("planDate", s.nextPlanDate().toString());
                if (s.nextRun().isBefore(today)) {
                    extra.put("late", true); // run inside the catch-up window
                }
                StandingInstruction next = s.afterOccurrence(calendar, now);
                store.update(next, "OCCURRENCE_DUE", "system:standing-instructions", "occurrence " + occurrence, now);
                events.standingInstructionChanged("payments.standing-instruction.occurrence-due.v1", s.tenantId(), s.instructionId(), null,
                        StandingInstructionEvents.data(next, extra));
                announced++;
            }
            int purged = store.purgeReferencesBefore(start.minus(referenceRetention));
            if (purged > 0) {
                LOG.info("deleted the sealed bill reference of {} finished repeating payments past the retention", purged);
            }
            return announced;
        });
    }

    /** The occurrence {@code s.nextOccurrence()} will not be paid: the plan moves on, the audit row and the event say why. */
    private StandingInstruction miss(StandingInstruction s, String reason, String actor, Instant now) {
        int occurrence = s.nextOccurrence();
        String executionDate = s.nextRun().toString();
        StandingInstruction next = s.afterOccurrence(calendar, now);
        store.update(next, "OCCURRENCE_MISSED", actor, "occurrence " + occurrence + ": " + reason, now);
        events.standingInstructionChanged(MISSED, s.tenantId(), s.instructionId(), null,
                StandingInstructionEvents.data(next, Map.of("occurrence", occurrence, "executionDate", executionDate, "reason", reason,
                        "customerAlert", MANDATORY_ALERT)));
        store.purgeReferenceWhenDone(s.tenantId(), s.instructionId());
        alerts.missed(next, occurrence, null);
        return next;
    }

    static final String MISSED = "payments.standing-instruction.occurrence-missed.v1";

    @Override
    public StandingInstruction missed(String tenantId, String instructionId, String partyId, int occurrence, String reason,
                                      String correlationId) {
        return tx.inTransaction(() -> {
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            String detail = "occurrence " + occurrence + ": " + reason;
            if (store.reportedMissed(tenantId, instructionId, occurrence)) {
                return s; // the customer is told once, also when a later report gives another reason
            }
            if (!store.occurrenceAnnounced(tenantId, instructionId, occurrence)) {
                throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "That occurrence was not due.");
            }
            if (store.orderOf(tenantId, instructionId, occurrence).isPresent()) {
                throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "That occurrence already has a payment.");
            }
            Instant now = clock.instant();
            store.audit(tenantId, instructionId, "OCCURRENCE_MISSED_REPORTED", "system:payment-process", detail, now);
            events.standingInstructionChanged(MISSED, tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(s, Map.of("occurrence", occurrence, "reason", reason, "customerAlert", MANDATORY_ALERT)));
            store.purgeReferenceWhenDone(tenantId, instructionId);
            alerts.missed(s, occurrence, correlationId);
            return s;
        });
    }

    @Override
    public Optional<String> billReference(String tenantId, String instructionId, String partyId) {
        return tx.inTransaction(() -> {
            StandingInstruction s = store.find(tenantId, instructionId).filter(i -> i.partyId().equals(partyId))
                    .orElseThrow(StandingInstructionService::notFound);
            Object sealed = s.creditor().get("billReferenceEnc");
            if (s.status() == StandingInstruction.Status.STOPPED || sealed == null) {
                return Optional.<String>empty();
            }
            store.audit(tenantId, instructionId, "REFERENCE_READ", "system:payment-process", "for the start of an occurrence", clock.instant());
            return Optional.of(references.open(tenantId, sealed.toString()));
        });
    }

    private StandingInstruction locked(String tenantId, String instructionId, String partyId) {
        return store.findForUpdate(tenantId, instructionId).filter(i -> i.partyId().equals(partyId)).orElseThrow(StandingInstructionService::notFound);
    }

    private static ProblemException notFound() {
        return ProblemException.notFound("STANDING_INSTRUCTION_NOT_FOUND", "Standing instruction not found.");
    }
}
