package com.horus.bap.customer.domain.model;

/** Customer party and payment eligibility facts owned by customer domain (W07). */
public record Party(String tenantId, String partyId, String fullName, String status, String kycState,
                    String segment, boolean restricted, String channel, String mobile, String email) {

    public Party {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId must not be blank");
        }
        status = (status == null || status.isBlank()) ? "ACTIVE" : status;
        kycState = (kycState == null || kycState.isBlank()) ? "CURRENT" : kycState;
        segment = (segment == null || segment.isBlank()) ? "RETAIL" : segment;
        channel = (channel == null || channel.isBlank()) ? "PWA" : channel;
    }
}
