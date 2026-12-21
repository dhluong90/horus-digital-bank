package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.RepairCase;

/** The events of payments operations, written to the outbox in the transaction of the change (AP-21). */
public interface OpsEvents {

    void repairOpened(RepairCase c, String correlationId);

    void repairPrepared(RepairCase c, String correlationId);

    /** Approved and applied: the order has changed (or the money case was raised) in the same transaction. */
    void repairApproved(RepairCase c, String correlationId);

    void repairRejected(RepairCase c, String correlationId);

    void moneyCaseRaised(MoneyCase c, String correlationId);

    void matchCompleted(MatchRun r, String correlationId);
}
