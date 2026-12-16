package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import java.util.List;

/** Cancel a scheduled payment, and see, skip or stop a repeating one (#311, #312). The customer is always the session's. */
public interface ScheduledPaymentsUseCase {

    void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId);

    List<StandingInstruction> list(String tenantId, String customerId);

    StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId);

    StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId);
}
