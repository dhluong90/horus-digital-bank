package com.horus.bap.coreacl.application.port.in;

import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import java.util.List;

/** The {@code /core/v1} operations. The tenant always comes from the caller's token. */
public interface CoreUseCase {

    CoreAccount account(String tenantId, String accountId);

    /** 201 with the new hold, or 200 with {@code replayed} for the stored hold of an earlier call with the same key. */
    HoldAnswer place(String tenantId, String key, PlaceHold request);

    List<Hold> findHolds(String tenantId, String reference, int limit);

    HoldAnswer release(String tenantId, String key, String holdId);

    record HoldAnswer(int status, Hold hold, boolean replayed) {
    }
}
