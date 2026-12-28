package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.application.port.in.RepairUseCase.AuditLine;
import com.horus.bap.payments.domain.model.ops.HubCheck;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The repair queue's tables. Every query carries the tenant. */
public interface RepairStore {

    /** False when the payment already has a case that is not done (the unique index is the backstop). */
    boolean insert(RepairCase c);

    Optional<RepairCase> find(String tenantId, String caseId);

    Optional<RepairCase> findForUpdate(String tenantId, String caseId);

    Optional<RepairCase> findNotDoneForPayment(String tenantId, String paymentId);

    Optional<RepairCase> findNotDoneForPaymentForUpdate(String tenantId, String paymentId);

    /** Writes the new state of a case read with {@link #findForUpdate} and bumps its version. Answers the case as stored. */
    RepairCase update(RepairCase c);

    /** Oldest first, after the cursor (openedAt, caseId), at most {@code limit}; the caller asks for one more to know whether a page follows. */
    List<RepairCase> list(String tenantId, RepairCase.Status status, String kind, Instant afterAt, String afterId, int limit);

    void insertCheck(HubCheck check);

    Optional<HubCheck> latestCheck(String tenantId, String caseId);

    Optional<HubCheck> findCheck(String tenantId, String checkId);

    List<HubCheck> checks(String tenantId, String caseId);

    /** Appends one audit row; call it in the transaction of the change it records. */
    void audit(String tenantId, String caseId, String paymentId, String action, String actor, String actorName, String actorRole,
               String otherActor, String otherName, String detail, Instant at);

    List<AuditLine> audit(String tenantId, String caseId);

    /** The database's clock, so every replica reads the same time for a lease. */
    Instant now();
}
