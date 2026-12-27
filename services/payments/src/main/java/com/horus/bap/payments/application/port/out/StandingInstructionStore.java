package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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

    /** Writes the new amount of the plan and an audit row naming {@code action}, in one statement. */
    void updateAmount(StandingInstruction instruction, String action, String actor, String detail, Instant at);

    /** Records that a step-up (the iam authorisation reference) was spent for this plan; false when it was used before. */
    boolean useStepUp(String tenantId, String authorisationRef, String instructionId, Instant at);

    /** The step-up the customer last confirmed a higher amount of this plan with, if any (D-122). */
    Optional<RaiseApproval> raiseApproval(String tenantId, String instructionId);

    record RaiseApproval(String authorisationRef, Instant at) {
    }

    /**
     * Claims, oldest first, ACTIVE plans of every tenant whose next occurrence is due on or before {@code today}; another replica
     * holding a row skips it ({@code FOR UPDATE SKIP LOCKED}). Call inside a transaction.
     */
    List<StandingInstruction> claimDue(LocalDate today, int limit);

    /** The plan and occurrence number an order belongs to. */
    Optional<OrderV2UseCase.Schedule> linkOf(String tenantId, String paymentId);

    /** Links the order of an occurrence; false when that occurrence already has one. */
    boolean linkOrder(String tenantId, String instructionId, int occurrence, String paymentId, Instant at);

    /** Appends an audit row without changing the plan (a read of the bill reference, a missed occurrence). */
    void audit(String tenantId, String instructionId, String action, String actor, String detail, Instant at);

    /** True when the occurrence was announced with occurrence-due; a skipped, missed or never-reached occurrence was not. */
    boolean occurrenceAnnounced(String tenantId, String instructionId, int occurrence);

    /** True when an audit row with this action and detail exists, so a repeated call can answer as the first did. */
    boolean audited(String tenantId, String instructionId, String action, String detail);

    /** The order of this occurrence, if one was linked. */
    Optional<String> orderOf(String tenantId, String instructionId, int occurrence);

    /** The first payment of each plan, by plan id, in one query. */
    Map<String, String> firstOrders(String tenantId, List<String> instructionIds);

    /** The day of the first payment of each plan whose first payment has not started, by plan id, in one query. */
    Map<String, LocalDate> firstWaiting(String tenantId, List<String> instructionIds, java.time.ZoneId businessZone);

    /** Deletes the sealed bill reference of the plan. Returns whether one was there. */
    boolean purgeReference(String tenantId, String instructionId);

    /** The same for a plan that is COMPLETED, but only once every announced payment has its order or was reported as missed. */
    boolean purgeReferenceWhenDone(String tenantId, String instructionId);

    /** Whether payment {@code occurrence} was reported as one that will not be made, for whatever reason. */
    boolean reportedMissed(String tenantId, String instructionId, int occurrence);

    /** Deletes the sealed bill reference of every plan that is not ACTIVE and last changed before {@code cutoff}; the retention rule. */
    int purgeReferencesBefore(Instant cutoff);
}
