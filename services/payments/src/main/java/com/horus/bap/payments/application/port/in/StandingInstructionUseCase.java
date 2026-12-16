package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.util.List;

/**
 * Standing instructions (#312, ADR-0009). An instruction is made with the first order that names a recurrence; from then the
 * customer can skip its next occurrence or stop it. {@code partyId} is the customer the Process layer or a BFF acts for; an
 * instruction of another customer looks like no instruction (404).
 */
public interface StandingInstructionUseCase {

    StandingInstruction get(String tenantId, String instructionId, String partyId);

    List<StandingInstruction> list(String tenantId, String partyId, int limit);

    /** The next occurrence will not be paid; the plan carries on with the one after. 409 when the plan is not ACTIVE. */
    StandingInstruction skip(String tenantId, String instructionId, String partyId, String correlationId);

    /** No occurrence is made from now on. Stopping a stopped plan changes nothing; a completed plan answers 409. */
    StandingInstruction stop(String tenantId, String instructionId, String partyId, String correlationId);

    /**
     * Announces every occurrence whose day has come with {@code payments.standing-instruction.occurrence-due.v1} and moves each plan
     * to its next occurrence, in one transaction. The Process layer makes the payment, so it runs through the standard process.
     * Returns how many were announced.
     */
    int announceDue(int batch);
}
