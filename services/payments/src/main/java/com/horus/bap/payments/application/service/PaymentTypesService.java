package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.PaymentTypesUseCase;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Lists the profile's payment types with their availability for a tenant. Reads only; a kill switch applies at once. */
public class PaymentTypesService implements PaymentTypesUseCase {

    private final OrderV2Policy policy;
    private final KillSwitchStore switches;

    public PaymentTypesService(OrderV2Policy policy, KillSwitchStore switches) {
        this.policy = policy;
        this.switches = switches;
    }

    @Override
    public List<PaymentTypeStatus> list(String tenantId) {
        Map<String, Boolean> off = switches.listSwitches(tenantId).stream()
                .collect(Collectors.toMap(TypeKillSwitch::paymentType, TypeKillSwitch::switchOff, (a, b) -> a || b));
        Map<String, String> levels = new TreeMap<>(policy.serviceLevels());
        return levels.entrySet().stream().map(e -> new PaymentTypeStatus(e.getKey(), e.getValue(),
                !policy.inactiveTypes().contains(e.getKey()) && !off.getOrDefault(e.getKey(), false))).toList();
    }
}
