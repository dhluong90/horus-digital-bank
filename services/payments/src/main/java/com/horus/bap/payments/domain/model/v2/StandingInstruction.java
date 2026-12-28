package com.horus.bap.payments.domain.model.v2;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * A recurring payment plan (ADR-0009). Created with the first order that names a {@code schedule.recurrence}; that order is
 * occurrence 1. Each later occurrence is a new order made through the standard payment process on its day, so the limits, the
 * eligibility and the screening run again then. Immutable: every change returns a new value.
 *
 * @param nextOccurrence the number of the occurrence that has not started yet
 * @param nextRun        the day that occurrence executes (the calendar already applied); null once no occurrence is left
 */
public record StandingInstruction(String tenantId, String instructionId, String partyId, String paymentType, String debtorAccountId,
                                  Money amount, Map<String, Object> creditor, String remittance, String creditorReference,
                                  Recurrence recurrence, LocalDate firstDate, Status status, int nextOccurrence, LocalDate nextRun,
                                  Instant createdAt, Instant updatedAt) {

    public enum Status { ACTIVE, STOPPED, COMPLETED }

    public StandingInstruction {
        creditor = creditor == null ? Map.of() : Map.copyOf(creditor);
    }

    /** The plan whose first occurrence is the order being created; occurrence 2 is next. */
    public static StandingInstruction start(String tenantId, String instructionId, String partyId, String paymentType,
                                            String debtorAccountId, Money amount, Map<String, Object> creditor, String remittance,
                                            String creditorReference, Recurrence recurrence, LocalDate firstDate,
                                            BusinessCalendar calendar, Instant now) {
        return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, amount, creditor, remittance,
                creditorReference, recurrence, firstDate, Status.ACTIVE, 1, null, now, now).afterOccurrence(calendar, now);
    }

    /** Occurrence {@code nextOccurrence} has started or been skipped: the next one is worked out, or the plan is complete. */
    public StandingInstruction afterOccurrence(BusinessCalendar calendar, Instant now) {
        int n = nextOccurrence + 1;
        if (!recurrence.exists(firstDate, n)) {
            return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, amount, creditor, remittance,
                    creditorReference, recurrence, firstDate, Status.COMPLETED, n, null, createdAt, now);
        }
        return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, amount, creditor, remittance,
                creditorReference, recurrence, firstDate, status, n, calendar.roll(recurrence.dateOf(firstDate, n), recurrence.rule()),
                createdAt, now);
    }

    /**
     * The plan as its customer sees it while its first payment, set for a later day, has not started: that payment is the next one, and the
     * plan is ACTIVE even when no other follows. Never stored; the count, the dates and the end do not change.
     */
    public StandingInstruction waitingForFirst(LocalDate day) {
        return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, amount, creditor, remittance,
                creditorReference, recurrence, firstDate, Status.ACTIVE, 1, day, createdAt, updatedAt);
    }

    public StandingInstruction stopped(Instant now) {
        return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, amount, creditor, remittance,
                creditorReference, recurrence, firstDate, Status.STOPPED, nextOccurrence, null, createdAt, now);
    }

    /** The same plan with another amount for the occurrences not yet started; payee, account, frequency and run count never change here (D-122). */
    public StandingInstruction withAmount(Money newAmount, Instant now) {
        return new StandingInstruction(tenantId, instructionId, partyId, paymentType, debtorAccountId, newAmount, creditor, remittance,
                creditorReference, recurrence, firstDate, status, nextOccurrence, nextRun, createdAt, now);
    }

    public boolean active() {
        return status == Status.ACTIVE;
    }

    /** The plan date of the next occurrence, before the calendar moved it. */
    public LocalDate nextPlanDate() {
        return recurrence.dateOf(firstDate, nextOccurrence);
    }
}
