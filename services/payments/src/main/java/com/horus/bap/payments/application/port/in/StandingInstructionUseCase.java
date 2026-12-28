package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Standing instructions (#312, ADR-0009). An instruction is made with the first order that names a recurrence; from then the
 * customer can skip its next occurrence or stop it. {@code partyId} is the customer the Process layer or a BFF acts for; an
 * instruction of another customer looks like no instruction (404).
 */
public interface StandingInstructionUseCase {

    StandingInstruction get(String tenantId, String instructionId, String partyId);

    /**
     * The plans as their customer sees them (#740): until the first payment has started, that payment is the next one. The other methods
     * take and return the plan as it is stored, where the first payment is already an order and the second is next.
     */
    List<StandingInstruction> asShown(String tenantId, List<StandingInstruction> plans);

    /** What a skip or a stop did: the plan, and the number of the payment that will not be made because of this call, if any. */
    record Changed(StandingInstruction plan, Integer cancelledOccurrence) {
    }

    /**
     * The payment of a plan announced last, the only later one an order may still be made for. {@code executionDate} is the plan's own date
     * after the calendar moved it, and what that order must name. {@code payable} is false once it is later than the catch-up window: it
     * is then reported as missed, never paid late.
     */
    record LastDue(int occurrence, LocalDate executionDate, boolean payable) {
    }

    /** Empty while only the first payment has come, and after the customer skipped the next one. */
    Optional<LastDue> lastDue(StandingInstruction plan);

    /** The same for one payment by its number; empty when it was not announced. */
    Optional<LastDue> due(StandingInstruction plan, int occurrence);

    List<StandingInstruction> list(String tenantId, String partyId, int limit);

    /**
     * The next payment will not be made; the plan carries on with the one after. The first payment counts while it waits for its day: its
     * order is cancelled in the same transaction. 409 when the plan is not ACTIVE or the first payment still waits for a confirmation.
     *
     * @param occurrence the payment the customer saw as the next one, or null for whichever is next. When it has started meanwhile it is
     *                   made and nothing is skipped: the plan names the one after it.
     */
    Changed skip(String tenantId, String instructionId, String partyId, Integer occurrence, String correlationId);

    /**
     * No payment is made from now on. A first payment that still waits for its day is cancelled in the same transaction; one that has
     * started goes on. Stopping a stopped plan changes nothing; a completed plan answers 409.
     */
    Changed stop(String tenantId, String instructionId, String partyId, String correlationId);

    /**
     * Changes the amount of the payments not yet started, a waiting first payment among them (D-122, #740). Lowering needs no step-up and is audited. Raising follows the
     * step-up rule of a payment on the new amount: where it asks for step-up, no token is {@code 422 STEP_UP_REQUIRED} and a token
     * that does not approve this plan and amount is {@code 422 STEP_UP_INVALID}. A change of payee, account, frequency or run count
     * is a new plan and is not possible here. The same amount again changes nothing. 409 when the plan is not ACTIVE.
     *
     * @param stepUpToken the customer's one-time token, spent here and not stored; null when not needed
     */
    StandingInstruction changeAmount(String tenantId, String instructionId, String partyId, com.horus.bap.commons.money.Money amount,
                                     String stepUpToken, String idempotencyKey, String correlationId);

    /**
     * Announces every occurrence whose day has come with {@code payments.standing-instruction.occurrence-due.v1} and moves each plan
     * to its next occurrence, in one transaction. The Process layer makes the payment, so it runs through the standard process.
     * Returns how many were announced.
     */
    int announceDue(int batch);

    /**
     * The Process layer could not start an announced occurrence (the plan was stopped meanwhile, or the creditor cannot repeat). Records
     * it and emits {@code payments.standing-instruction.occurrence-missed.v1} so the customer is told; repeating the report changes
     * nothing. 409 when the occurrence was never announced or already has a payment.
     */
    StandingInstruction missed(String tenantId, String instructionId, String partyId, int occurrence, String reason, String correlationId);

    /**
     * The customer's bill reference of a BILLER plan, opened for the Process layer on the day an occurrence starts; empty once the plan
     * stopped or its reference was deleted. Every read is audited.
     */
    Optional<String> billReference(String tenantId, String instructionId, String partyId);
}
