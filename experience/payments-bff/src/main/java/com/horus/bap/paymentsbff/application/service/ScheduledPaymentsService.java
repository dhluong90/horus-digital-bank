package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.ScheduledPaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.ScheduledPaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** Passes the customer's request to payments, which decides who owns what and what state allows it; nothing is decided here. */
public class ScheduledPaymentsService implements ScheduledPaymentsUseCase {

    private final ScheduledPaymentsGateway payments;

    public ScheduledPaymentsService(ScheduledPaymentsGateway payments) {
        this.payments = payments;
    }

    @Override
    public void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId) {
        payments.cancel(tenantId, customerId, idempotencyKey, paymentId);
    }

    @Override
    public List<StandingInstruction> list(String tenantId, String customerId) {
        return payments.list(tenantId, customerId);
    }

    @Override
    public StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId, Integer occurrence) {
        return payments.skip(tenantId, customerId, idempotencyKey, instructionId, occurrence);
    }

    @Override
    public StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId) {
        return payments.stop(tenantId, customerId, idempotencyKey, instructionId);
    }

    @Override
    public JsonNode scheduledOneOffs(String tenantId, String customerId, String cursor, Integer limit) {
        return payments.scheduledOneOffs(tenantId, customerId, cursor, limit);
    }

    @Override
    public StandingInstruction changeAmount(String tenantId, String customerId, String idempotencyKey, String instructionId, Money amount,
                                            String stepUpToken) {
        return payments.changeAmount(tenantId, customerId, idempotencyKey, instructionId, amount, stepUpToken);
    }

    @Override
    public Optional<LocalDate> runsOn(String tenantId, String customerId, String paymentId) {
        return payments.runsOn(tenantId, customerId, paymentId);
    }
}
