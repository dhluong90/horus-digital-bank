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

    KillSwitchChange propose(Propose command);

    KillSwitchChange approve(Approve command);

    KillSwitchChange reject(Reject command);

    KillSwitchChange get(String tenantId, String changeId);

    List<KillSwitchChange> list(String tenantId, KillSwitchChangeStatus status);

    /** The state of each payment type that was ever switched, once, under the name its orders are sent under. */
    List<TypeKillSwitch> switches(String tenantId);

    /** The payment types a switch can be set on, each once. */
    List<String> switchableTypes();
}
