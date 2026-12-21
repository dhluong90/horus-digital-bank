package com.horus.bap.payments.application.port.out;

import java.time.Instant;
import java.util.Optional;

/**
 * When the customer's device was bound, read from iam (device facts). Used only by the step-up rule's new-device cooling-off
 * (D-104, D-139). An iam that cannot answer is {@link Unavailable}; the rule then asks for step-up (fail closed).
 */
public interface DeviceBindings {

    /** @return when the device was bound and is active; empty when iam does not know the device or it is not active */
    Optional<Instant> activatedAt(String tenantId, String partyId, String deviceId);

    final class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
