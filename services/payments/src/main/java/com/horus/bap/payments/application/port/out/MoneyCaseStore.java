package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ops.MoneyCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MoneyCaseStore {

    /** Stores the case; when one already exists for the same source and reference, returns that one instead (opening twice is one case). */
    MoneyCase insertOnce(MoneyCase c);

    Optional<MoneyCase> findBySource(String tenantId, MoneyCase.Source source, String sourceRef);

    /** Newest first, after the cursor (createdAt, id). */
    List<MoneyCase> list(String tenantId, Instant afterAt, String afterId, int limit);
}
