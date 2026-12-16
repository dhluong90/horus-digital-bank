package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads and changes standing instructions. Each change, its audit row and its event commit together (outbox). */
public class StandingInstructionService implements StandingInstructionUseCase {

    private final StandingInstructionStore store;
    private final EventPublisher events;
    private final Transactions tx;
    private final BusinessCalendar calendar;
    private final Clock clock;
    private final ZoneId businessZone;

    public StandingInstructionService(StandingInstructionStore store, EventPublisher events, Transactions tx, BusinessCalendar calendar,
                                      Clock clock, ZoneId businessZone) {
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
                    StandingInstructionEvents.data(next, Map.of("skippedOccurrence", skipped)));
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
            events.standingInstructionChanged("payments.standing-instruction.stopped.v1", tenantId, instructionId, correlationId,
                    StandingInstructionEvents.data(stopped, null));
            return stopped;
        });
    }

    @Override
    public int announceDue(int batch) {
        LocalDate today = clock.instant().atZone(businessZone).toLocalDate();
        return tx.inTransaction(() -> {
            int announced = 0;
            for (StandingInstruction s : store.claimDue(today, batch)) {
                Instant now = clock.instant();
                int occurrence = s.nextOccurrence();
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("occurrence", occurrence);
                extra.put("executionDate", s.nextRun().toString());
                extra.put("planDate", s.nextPlanDate().toString());
                StandingInstruction next = s.afterOccurrence(calendar, now);
                store.update(next, "OCCURRENCE_DUE", "system:standing-instructions", "occurrence " + occurrence, now);
                events.standingInstructionChanged("payments.standing-instruction.occurrence-due.v1", s.tenantId(), s.instructionId(), null,
                        StandingInstructionEvents.data(next, extra));
                announced++;
            }
            return announced;
        });
    }

    private StandingInstruction locked(String tenantId, String instructionId, String partyId) {
        return store.findForUpdate(tenantId, instructionId).filter(i -> i.partyId().equals(partyId)).orElseThrow(StandingInstructionService::notFound);
    }

    private static ProblemException notFound() {
        return ProblemException.notFound("STANDING_INSTRUCTION_NOT_FOUND", "Standing instruction not found.");
    }
}
