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

    /** The next occurrence will not be paid; the plan carries on with the one after. 409 when the plan is not ACTIVE. */
    StandingInstruction skip(String tenantId, String instructionId, String partyId, String correlationId);

    /** No occurrence is made from now on. Stopping a stopped plan changes nothing; a completed plan answers 409. */
    StandingInstruction stop(String tenantId, String instructionId, String partyId, String correlationId);

    /**
     * Changes the amount of the occurrences not yet started (D-122). Lowering needs no step-up and is audited. Raising follows the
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
