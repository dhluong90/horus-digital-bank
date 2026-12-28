package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.PaymentTypesUseCase;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Lists the profile's payment types with their availability for a tenant. Reads only; a kill switch applies at once. */
public class PaymentTypesService implements PaymentTypesUseCase {

    private final OrderV2Policy policy;
    private final KillSwitchStore switches;
    private final SwitchTypes types;

    public PaymentTypesService(OrderV2Policy policy, KillSwitchStore switches, SwitchTypes types) {
        this.policy = policy;
        this.switches = switches;
        this.types = types;
    }

    @Override
    public List<PaymentTypeStatus> list(String tenantId) {
        List<TypeKillSwitch> stored = switches.listSwitches(tenantId);
        Map<String, String> levels = new TreeMap<>(policy.serviceLevels());
        return levels.entrySet().stream().map(e -> new PaymentTypeStatus(e.getKey(), e.getValue(),
                !policy.inactiveTypes().contains(e.getKey()) && !types.stops(stored, e.getKey()),
                policy.proxyMethodsOf(e.getKey()))).toList();
    }
}
