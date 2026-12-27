package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Manage kill-switch settings and operator payment blocks, and evaluate controls for a party (W19). */
public interface ControlUseCase {

    record SetKillSwitch(
        String tenantId,
        String partyId,
        long expectedVersion,
        boolean killSwitch,
        String reason,
        String actor,
        String correlationId
    ) {}

    record CreateBlock(
        String tenantId,
        String partyId,
        String paymentType,
        String reason,
        Instant expiresAt,
        String actor,
        String correlationId,
        String actorName,
        String partyNameMasked,
        Long lapseAfterSeconds
    ) {
        public CreateBlock(String tenantId, String partyId, String paymentType, String reason, Instant expiresAt, String actor,
                           String correlationId) {
            this(tenantId, partyId, paymentType, reason, expiresAt, actor, correlationId, null, null, null);
        }
    }

    /** {@code linkedCustomerIds}: the customer numbers the operator holds; empty for none, {@code null} when the token does not say. */
    record ApproveBlock(
        String tenantId,
        String blockId,
        long expectedVersion,
        String actor,
        String correlationId,
        String actorName,
        Set<String> linkedCustomerIds
    ) {}

    record LiftBlock(
        String tenantId,
        String blockId,
        long expectedVersion,
        String reason,
        String actor,
        String correlationId,
        String actorName,
        Set<String> linkedCustomerIds
    ) {}

    /** Refuses a time outside the bank's limit; null is the bank's own time. For a check before anything else is asked. */
    void requireLapse(Long lapseAfterSeconds);

    ControlEvaluation evaluate(String tenantId, String partyId, String paymentType, String correlationId);

    PaymentControl setKillSwitch(SetKillSwitch command);

    /**
     * Blocks one customer; {@code partyId} is required (D-151). The block ends at {@code expiresAt}, else {@code lapseAfterSeconds} from now,
     * else after the bank's own time; always later than now and within that time, by the database clock, unless another person approves it.
     */
    PaymentBlock createBlock(CreateBlock command);

    /**
     * Blocks one customer (#666). {@code partyId} is required, so this can never block every customer. Throws {@code BlockAlreadyInForce}
     * when a block of the same customer already stops this payment type. Call it in a transaction.
     */
    PaymentBlock blockCustomer(CreateBlock command);

    PaymentBlock approveBlock(ApproveBlock command);

    PaymentBlock liftBlock(LiftBlock command);

    PaymentBlock getBlock(String tenantId, String blockId);

    List<PaymentBlock> listBlocks(String tenantId, String partyId);

    /** @return every name of a payment type a block can carry: the one orders are sent under first, then the others by code */
    Set<String> namesOf(String paymentType);

    List<ControlAuditEntry> listAudit(String tenantId, String partyId, int limit);
}
