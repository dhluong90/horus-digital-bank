package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Standing instructions and their audit trail. Every query carries the tenant; every change writes its audit row in the same statement. */
public interface StandingInstructionStore {

    void insert(StandingInstruction instruction, String actor);

    Optional<StandingInstruction> find(String tenantId, String instructionId);

    /** Locks the row so a skip, a stop and the occurrence job run one after the other. */
    Optional<StandingInstruction> findForUpdate(String tenantId, String instructionId);

    /** Newest first. */
    List<StandingInstruction> listByParty(String tenantId, String partyId, int limit);

    /** Writes the new state of the plan and an audit row naming {@code action}. */
    void update(StandingInstruction instruction, String action, String actor, String detail, Instant at);

    /**
     * Claims, oldest first, ACTIVE plans of every tenant whose next occurrence is due on or before {@code today}; another replica
     * holding a row skips it ({@code FOR UPDATE SKIP LOCKED}). Call inside a transaction.
     */
    List<StandingInstruction> claimDue(LocalDate today, int limit);

    /** The plan and occurrence number an order belongs to. */
    Optional<OrderV2UseCase.Schedule> linkOf(String tenantId, String paymentId);

    /** Links the order of an occurrence; false when that occurrence already has one. */
    boolean linkOrder(String tenantId, String instructionId, int occurrence, String paymentId, Instant at);
}
