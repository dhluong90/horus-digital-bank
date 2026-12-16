package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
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
    private final EventPublisher events;
    private final Transactions tx;
    private final BusinessCalendar calendar;
    private final Clock clock;
    private final ZoneId businessZone;
    private final int catchUpDays;
    private final Duration referenceRetention;
    private final BillReferenceProtector references;

    /** What a customer must be told about, whatever their alert settings (D-122): carried on the event for the notification service. */
    static final String MANDATORY_ALERT = "MANDATORY";

    private static final Logger LOG = LoggerFactory.getLogger(StandingInstructionService.class);

    /**
     * @param catchUpDays        an occurrence still due within this many days of its run day is paid late; an older one is marked missed
     * @param referenceRetention how long a stopped or completed plan may keep its sealed bill reference before the sweep deletes it
     */
    public StandingInstructionService(StandingInstructionStore store, EventPublisher events, Transactions tx, BusinessCalendar calendar,
                                      Clock clock, ZoneId businessZone, int catchUpDays, Duration referenceRetention,
                                      BillReferenceProtector references) {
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
    public List<StandingInstruction> list(String tenantId, String partyId, int limit) {
        return store.listByParty(tenantId, partyId, limit);
    }

    @Override
    public StandingInstruction skip(String tenantId, String instructionId, String partyId, String correlationId) {
        return tx.inTransaction(() -> {
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            if (!s.active()) {
                throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "The repeating payment is " + s.status() + ", not ACTIVE.");
            }
            Instant now = clock.instant();
            int skipped = s.nextOccurrence();
            StandingInstruction next = s.afterOccurrence(calendar, now);
            store.update(next, "SKIPPED", "customer:" + partyId, "occurrence " + skipped, now);
            events.standingInstructionChanged("payments.standing-instruction.skipped.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(next, Map.of("skippedOccurrence", skipped, "customerAlert", MANDATORY_ALERT)));
            if (!next.active()) {
                store.purgeReference(tenantId, instructionId); // nothing is left to pay: the sealed reference goes with the plan
            }
            return next;
        });
    }

    @Override
    public StandingInstruction stop(String tenantId, String instructionId, String partyId, String correlationId) {
        return tx.inTransaction(() -> {
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            if (s.status() == StandingInstruction.Status.STOPPED) {
                return s;
            }
            if (!s.active()) {
                throw ProblemException.conflict("STANDING_INSTRUCTION_STATE_CONFLICT", "The repeating payment is " + s.status() + ", not ACTIVE.");
            }
            Instant now = clock.instant();
            StandingInstruction stopped = s.stopped(now);
            store.update(stopped, "STOPPED", "customer:" + partyId, null, now);
            store.purgeReference(tenantId, instructionId);
            events.standingInstructionChanged("payments.standing-instruction.stopped.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(stopped, Map.of("customerAlert", MANDATORY_ALERT)));
            return stopped;
        });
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
        if (!next.active()) {
            store.purgeReference(s.tenantId(), s.instructionId());
        }
        return next;
    }

    static final String MISSED = "payments.standing-instruction.occurrence-missed.v1";

    @Override
    public StandingInstruction missed(String tenantId, String instructionId, String partyId, int occurrence, String reason,
                                      String correlationId) {
        return tx.inTransaction(() -> {
            StandingInstruction s = locked(tenantId, instructionId, partyId);
            String detail = "occurrence " + occurrence + ": " + reason;
            if (store.audited(tenantId, instructionId, "OCCURRENCE_MISSED_REPORTED", detail)) {
                return s; // the same report again changes nothing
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
