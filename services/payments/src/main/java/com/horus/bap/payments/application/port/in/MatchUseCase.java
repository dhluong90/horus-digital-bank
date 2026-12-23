package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import java.time.LocalDate;

/**
 * Match our orders to the hub's status report for a business day (#330, D-126, D-127). A run reads the whole report, then compares; it
 * changes no order and opens no case. An operator may take a difference into repair, or open a money case for an order only the hub holds.
 */
public interface MatchUseCase {

    record RunResult(MatchRun run, boolean created) {
    }

    /** What an operator did with one difference: the repair case or the money case it now links to. */
    record Linked(MatchItem item, RepairCase repairCase, MoneyCase moneyCase) {
    }

    /**
     * Runs the match for the day. The same hub report (the same {@code lastChangeAt}) gives the run already stored; a later change at the
     * hub, such as a return after close, gives a new revision. A report the hub cannot give in full ends the call: a partial report never
     * proves an order missing.
     */
    RunResult run(String tenantId, LocalDate businessDate, OpsActor actor);

    Paged<MatchRun> runs(String tenantId, LocalDate businessDate, String cursor, int limit);

    MatchRun run(String tenantId, String runId);

    Paged<MatchItem> items(String tenantId, String runId, MatchOutcome outcome, boolean needsWorkOnly, String cursor, int limit);

    /** Takes a mismatch or an ours-only exception into repair: the open case of the payment, or a new one of the match kind. Maker only. */
    Linked openRepair(String tenantId, String itemId, OpsActor actor, String correlationId);

    /** For an order only the hub holds (D-127): a money case owned by Payments Operations, raised to Security and Fraud when the profile says. Maker only. */
    Linked openMoneyCase(String tenantId, String itemId, OpsActor actor, String note, String correlationId);

    Paged<MoneyCase> moneyCases(String tenantId, String cursor, int limit);
}
