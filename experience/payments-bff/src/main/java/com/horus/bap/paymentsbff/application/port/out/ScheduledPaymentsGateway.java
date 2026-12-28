package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** What the customer can do to a payment that waits for a day or repeats, in {@code payments} (#311, #312). A refusal is a {@link PaymentProcess.Refused}. */
public interface ScheduledPaymentsGateway {

    /** Ends a scheduled payment before its day; payments checks that it is the customer's own and still waiting. */
    void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId);

    List<StandingInstruction> list(String tenantId, String customerId);

    /** Skips the next payment only. {@code occurrence} is the one the customer saw as next, or null; when it has started, nothing is skipped (#740). */
    StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId, Integer occurrence);

    /** Ends the plan, with a first payment that still waits for its day; payments already made or started stay. */
    StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId);

    /** One page of the customer's one-off scheduled payments, as payments answers it (#311). */
    JsonNode scheduledOneOffs(String tenantId, String customerId, String cursor, Integer limit);

    /**
     * Changes the amount of the plan's later payments (D-122). A raise needs {@code stepUpToken}; payments refuses with
     * STEP_UP_REQUIRED when it is missing or STEP_UP_INVALID when iam does not accept it.
     */
    StandingInstruction changeAmount(String tenantId, String customerId, String idempotencyKey, String instructionId, Money amount,
                                     String stepUpToken);

    /** The working day a scheduled payment runs, after the calendar moved it; empty when the payment is not the customer's own or has none. */
    Optional<LocalDate> runsOn(String tenantId, String customerId, String paymentId);
}
