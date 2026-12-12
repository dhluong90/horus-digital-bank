package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
import java.util.List;
import java.util.Optional;

public interface BankLimitStore {

    void insertChange(BankLimitChange change);

    Optional<BankLimitChange> findChange(String tenantId, String changeId);

    Optional<BankLimitChange> findChangeForUpdate(String tenantId, String changeId);

    boolean updateChange(BankLimitChange updated, long expectedVersion);

    List<BankLimitChange> listChanges(String tenantId, BankLimitChangeStatus status);

    void upsertCap(BankLimitCap cap);

    List<BankLimitCap> listCaps(String tenantId);

    /** The cap that governs a payment: the one for its channel, else the one for every channel. */
    Optional<BankLimitCap> findCap(String tenantId, String limitType, String channel);
}
