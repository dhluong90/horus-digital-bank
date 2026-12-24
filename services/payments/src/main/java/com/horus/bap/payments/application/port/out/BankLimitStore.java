package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface BankLimitStore {

    void insertChange(BankLimitChange change);

    Optional<BankLimitChange> findChange(String tenantId, String changeId);

    Optional<BankLimitChange> findChangeForUpdate(String tenantId, String changeId);

    boolean updateChange(BankLimitChange updated, long expectedVersion);

    List<BankLimitChange> listChanges(String tenantId, BankLimitChangeStatus status);

    void upsertCap(BankLimitCap cap);

    /**
     * Removes the caps of these names of one limit type for exactly this channel, before the newly approved cap is stored.
     *
     * @return the caps removed, so the approval can say what it replaced
     */
    List<BankLimitCap> removeCaps(String tenantId, Set<String> limitTypeNames, String channel);

    List<BankLimitCap> listCaps(String tenantId);

    /**
     * The caps that govern a payment: the one for its channel and the one for every channel, both when both exist. A caller
     * without a channel gets every cap of the payment type, the channel caps as well as ALL, so leaving the channel out can never
     * be the looser path (fail closed). A cap stored under any of the names of the limit type counts.
     */
    List<BankLimitCap> findApplicableCaps(String tenantId, Set<String> limitTypeNames, String channel);
}
