package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ops.HubCheck;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import java.time.Instant;
import java.util.List;

/**
 * The four-eyes repair queue (#328, D-124 to D-126). A maker claims a case for a lease, asks the hub, and prepares one action; a
 * different person, a checker, approves or rejects. Every state change writes its audit row and its event in the transaction of the change.
 * No action resubmits an order to the hub (D-082).
 */
public interface RepairUseCase {

    record Open(String tenantId, String paymentId, String kind, String reasonCode, String reasonText, String correlationId) {
    }

    /** What a maker prepares: the action, the reason for a failure or a release, a note, and for a resolution the hub answer it rests on. */
    record Prepare(RepairCase.Action action, String reasonCode, String note, String hubCheckId) {
    }

    record AuditLine(String action, String actor, String actorName, String actorRole, String otherActor, String otherName, String detail,
                     Instant at) {
    }

    /** What the second person reads before deciding: the case, the stored hub answers, the trail, and the raised money case if any. */
    record Detail(RepairCase repairCase, List<HubCheck> hubChecks, List<AuditLine> audit, MoneyCase moneyCase) {
    }

    /** Opens a case for a payment, once: an open case of the payment is returned instead. The kind must be one the bank allows. */
    RepairCase open(Open command);

    Paged<RepairCase> list(String tenantId, RepairCase.Status status, String kind, String cursor, int limit);

    Detail detail(String tenantId, String caseId);

    /** A maker only. Held by someone else under a lease that has not run out: 409 {@code REPAIR_CASE_HELD}. */
    RepairCase claim(String tenantId, String caseId, OpsActor actor, String correlationId);

    /** The holder gives the case up, or a checker clears a lease that ran out (audited). */
    RepairCase releaseLease(String tenantId, String caseId, OpsActor actor, String correlationId);

    /** Asks the hub for the order's status and stores the answer (D-126). The call runs outside any transaction. The holder only. */
    HubCheck checkHub(String tenantId, String caseId, OpsActor actor, String correlationId);

    RepairCase prepare(String tenantId, String caseId, OpsActor actor, Prepare command, String correlationId);

    /**
     * A checker who is not the person who prepared. {@code readVersion} is the version of the case the checker read (null: not given): a case
     * that changed since is refused with 412, under the same lock as the change. Applies the action to the order, in one transaction with the audit and the events.
     */
    RepairCase approve(String tenantId, String caseId, OpsActor actor, String note, Long readVersion, String correlationId);

    /** Back to the queue, unclaimed, with the reason kept (D-125). {@code readVersion} as for an approval. */
    RepairCase reject(String tenantId, String caseId, OpsActor actor, String reason, Long readVersion, String correlationId);
}
