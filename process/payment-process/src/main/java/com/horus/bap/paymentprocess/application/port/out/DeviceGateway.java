package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;
import java.util.Optional;

/** The customer's device bindings, read from iam (W17). */
public interface DeviceGateway {

    /** A device binding: ACTIVE or REVOKED, and when it was activated. */
    record DeviceFacts(String deviceId, String status, Instant activatedAt) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /** Empty when iam has no such device for the customer. An iam that cannot answer throws {@link DownstreamUnavailableException}. */
    Optional<DeviceFacts> deviceFacts(String tenantId, String partyId, String deviceId);
}
