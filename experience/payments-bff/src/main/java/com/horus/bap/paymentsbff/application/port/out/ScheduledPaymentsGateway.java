package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import java.util.List;

/** What the customer can do to a payment that waits for a day or repeats, in {@code payments} (#311, #312). A refusal is a {@link PaymentProcess.Refused}. */
public interface ScheduledPaymentsGateway {

    /** Ends a scheduled payment before its day; payments checks that it is the customer's own and still waiting. */
    void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId);

    List<StandingInstruction> list(String tenantId, String customerId);

    /** Skips the next payment only. */
    StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId);

    /** Ends the plan; payments already made stay. */
    StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId);
}
