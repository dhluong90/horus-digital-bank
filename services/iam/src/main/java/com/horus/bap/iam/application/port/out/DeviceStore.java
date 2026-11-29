package com.horus.bap.iam.application.port.out;

import com.horus.bap.iam.domain.model.DeviceBinding;
import java.util.Optional;

/** Persistence port for enrolled customer device bindings. */
public interface DeviceStore {

    Optional<DeviceBinding> findDevice(String tenantId, String partyId, String deviceId);
}
