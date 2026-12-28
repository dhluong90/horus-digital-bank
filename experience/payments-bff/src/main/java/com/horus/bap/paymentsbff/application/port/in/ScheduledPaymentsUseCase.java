package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** Cancel a scheduled payment, and see, skip or stop a repeating one (#311, #312). The customer is always the session's. */
public interface ScheduledPaymentsUseCase {

    void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId);

    List<StandingInstruction> list(String tenantId, String customerId);

    StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId, Integer occurrence);

    StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId);

    JsonNode scheduledOneOffs(String tenantId, String customerId, String cursor, Integer limit);

    StandingInstruction changeAmount(String tenantId, String customerId, String idempotencyKey, String instructionId, Money amount,
                                     String stepUpToken);

    Optional<LocalDate> runsOn(String tenantId, String customerId, String paymentId);
}
