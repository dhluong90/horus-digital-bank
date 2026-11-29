package com.horus.bap.iam.application.service;

import com.horus.bap.iam.application.port.in.DeviceQuery;
import com.horus.bap.iam.application.port.out.DeviceStore;
import com.horus.bap.iam.domain.model.DeviceBinding;

/** Resolves device binding facts for cooling-off evaluation. */
public class DeviceService implements DeviceQuery {

    private final DeviceStore store;

    public DeviceService(DeviceStore store) {
        this.store = store;
    }

    @Override
    public DeviceBinding deviceFacts(String tenantId, String partyId, String deviceId) {
        return store.findDevice(tenantId, partyId, deviceId)
                .orElseThrow(() -> new DeviceNotFound("DEVICE_NOT_FOUND",
                        "Device " + deviceId + " was not found for party " + partyId));
    }
}
