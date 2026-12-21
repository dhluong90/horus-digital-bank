package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ops.MoneyCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MoneyCaseStore {

    /** The case as stored, and whether this call stored it: only the call that did may raise the event and write the audit row. */
    record Stored(MoneyCase moneyCase, boolean inserted) {
    }

    /** Stores the case; when one already exists for the same source and reference, returns that one instead (opening twice is one case). */
    Stored insertOnce(MoneyCase c);

    /** Appends to the append-only reconciliation audit (a match run started, a money case raised); call in the transaction of the change. */
    void audit(String tenantId, String action, String subjectId, String actor, String actorName, String actorRole, String detail, Instant at);

    Optional<MoneyCase> findBySource(String tenantId, MoneyCase.Source source, String sourceRef);

    /** Newest first, after the cursor (createdAt, id). */
    List<MoneyCase> list(String tenantId, Instant afterAt, String afterId, int limit);
}
