package com.horus.bap.ledger.domain.model;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;

/** Per-tenant close-of-business window and policy (W33). */
public record TenantPolicy(String tenantId, String timeZone, boolean cobOpen, LocalTime cobStart, LocalTime cobEnd,
                           String cobPolicy) {

    public TenantPolicy {
        timeZone = (timeZone == null || timeZone.isBlank()) ? "Asia/Singapore" : timeZone;
        ZoneId.of(timeZone); // fail fast on invalid IANA zone
        cobPolicy = (cobPolicy == null || cobPolicy.isBlank()) ? "REJECT" : cobPolicy;
        if (!"REJECT".equals(cobPolicy) && !"STAND_IN".equals(cobPolicy)) {
            throw new IllegalArgumentException("unsupported cobPolicy: " + cobPolicy);
        }
    }

    public static TenantPolicy openDefault(String tenantId) {
        return new TenantPolicy(tenantId, "Asia/Singapore", false, null, null, "REJECT");
    }

    public boolean isClosedAt(Instant now) {
        if (cobOpen) {
            return true;
        }
        if (cobStart == null || cobEnd == null || cobStart.equals(cobEnd)) {
            return false;
        }
        LocalTime local = LocalTime.ofInstant(now, ZoneId.of(timeZone));
        if (cobStart.isBefore(cobEnd)) {
            return !local.isBefore(cobStart) && local.isBefore(cobEnd);
        }
        return !local.isBefore(cobStart) || local.isBefore(cobEnd);
    }

    public boolean rejectsWhenClosed() {
        return "REJECT".equals(cobPolicy);
    }
}
