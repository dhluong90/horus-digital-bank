package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.KillSwitchChange;
import com.horus.bap.payments.domain.model.KillSwitchChangeStatus;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface KillSwitchStore {

    void insertChange(KillSwitchChange change);

    Optional<KillSwitchChange> findChange(String tenantId, String changeId);

    Optional<KillSwitchChange> findChangeForUpdate(String tenantId, String changeId);

    boolean updateChange(KillSwitchChange updated, long expectedVersion);

    List<KillSwitchChange> listChanges(String tenantId, KillSwitchChangeStatus status);

    void upsertSwitch(TypeKillSwitch kill);

    List<TypeKillSwitch> listSwitches(String tenantId);

    /** Removes the switches stored under these names. */
    void deleteSwitches(String tenantId, Collection<String> paymentTypes);

    /** Holds the payment type until the transaction ends, so two approvals for one type follow each other. */
    void lockType(String tenantId, String paymentType);

    /** The stops that still stand beside the newest one of their type, which {@link #listSwitches} answers. */
    List<TypeKillSwitch> listEarlierStops(String tenantId);

    void insertEarlierStop(TypeKillSwitch stop);

    /** Removes the earlier stops stored under these names. */
    void deleteEarlierStops(String tenantId, Collection<String> paymentTypes);
}
