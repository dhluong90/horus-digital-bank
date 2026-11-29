package com.horus.bap.iam.application.port.in;

import com.horus.bap.iam.domain.model.DeviceBinding;

/** Query operations for customer device binding facts. */
public interface DeviceQuery {

    DeviceBinding deviceFacts(String tenantId, String partyId, String deviceId);
}
