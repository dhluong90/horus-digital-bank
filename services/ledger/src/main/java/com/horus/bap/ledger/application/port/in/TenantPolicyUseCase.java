package com.horus.bap.ledger.application.port.in;

import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.time.LocalTime;

public interface TenantPolicyUseCase {

    record ConfigureCobPolicy(String tenantId, String timeZone, boolean cobOpen, LocalTime cobStart, LocalTime cobEnd,
                              String cobPolicy) {
    }

    TenantPolicy policyOf(String tenantId);

    TenantPolicy configure(ConfigureCobPolicy command);
}
