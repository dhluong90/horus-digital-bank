package com.horus.bap.iam.domain.model;

import java.time.Instant;

/** Enrolled device binding for a customer party within a tenant. */
public record DeviceBinding(String tenantId, String partyId, String deviceId, String deviceLabel,
                            String status, Instant activatedAt) {
}
