package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.StandingInstructionUseCase.LastDue;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Which later payments of a plan can still be made. Every payment that was announced can, whatever the plan did since: the customer may
 * have skipped the next one, or a weekend may have put several on one day. It ends with its order, with a report that it was missed, or
 * when the catch-up days are over. The read of a plan and the creation of an order both ask here, so they always agree.
 */
record AnnouncedPayments(StandingInstructionStore store, BusinessCalendar calendar, int catchUpDays) {

    /** Payment {@code n} of the plan with the plan's own day for it, or empty when it was never announced. */
    Optional<LastDue> find(StandingInstruction plan, int n, LocalDate today) {
        if (n < 2 || !store.occurrenceAnnounced(plan.tenantId(), plan.instructionId(), n)) {
            return Optional.empty();
        }
        LocalDate day = calendar.roll(plan.recurrence().dateOf(plan.firstDate(), n), plan.recurrence().rule());
        boolean payable = !day.isBefore(today.minusDays(catchUpDays)) && !store.reportedMissed(plan.tenantId(), plan.instructionId(), n);
        return Optional.of(new LastDue(n, day, payable));
    }
}
