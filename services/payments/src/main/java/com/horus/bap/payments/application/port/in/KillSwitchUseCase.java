package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.KillSwitchChange;
import com.horus.bap.payments.domain.model.KillSwitchChangeStatus;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.util.List;

/** Kill switch per payment type for every customer, changed by maker-checker (#305). */
public interface KillSwitchUseCase {

    record Propose(String tenantId, String paymentType, boolean switchOff, String reason, String actor, String correlationId) {}

    record Approve(String tenantId, String changeId, long expectedVersion, String actor, String correlationId) {}

    record Reject(String tenantId, String changeId, long expectedVersion, String reason, String actor, String correlationId) {}

    /**
     * What is in force for one payment type.
     *
     * @param current the state, and the change that set it last
     * @param stops every stop in force, newest first; empty while the type is on
     */
    record TypeState(TypeKillSwitch current, List<TypeKillSwitch> stops) {}

    KillSwitchChange propose(Propose command);

    KillSwitchChange approve(Approve command);

    KillSwitchChange reject(Reject command);

    KillSwitchChange get(String tenantId, String changeId);

    List<KillSwitchChange> list(String tenantId, KillSwitchChangeStatus status);

    /** The state of each payment type that was ever switched, once, under the name its orders are sent under. */
    List<TypeState> switches(String tenantId);

    /** The payment types a switch can be set on, each once. */
    List<String> switchableTypes();
}
