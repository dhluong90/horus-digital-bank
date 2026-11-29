package com.horus.bap.payments.domain.model;

import java.util.Objects;

/** Registered biller and its ONUS or FAST settlement destination (W14). */
public record Biller(
    String tenantId,
    String billerCode,
    String billerName,
    SettlementMode settlementMode,
    String settlementAccountId,
    String settlementBankCode,
    String referenceRegex,
    BillerStatus status
) {

    public Biller {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (billerCode == null || billerCode.isBlank()) {
            throw new IllegalArgumentException("billerCode is required");
        }
        if (billerName == null || billerName.isBlank()) {
            throw new IllegalArgumentException("billerName is required");
        }
        Objects.requireNonNull(settlementMode, "settlementMode");
        if (settlementAccountId == null || settlementAccountId.isBlank()) {
            throw new IllegalArgumentException("settlementAccountId is required");
        }
        if (settlementBankCode == null || settlementBankCode.isBlank()) {
            throw new IllegalArgumentException("settlementBankCode is required");
        }
        if (referenceRegex == null || referenceRegex.isBlank()) {
            throw new IllegalArgumentException("referenceRegex is required");
        }
        Objects.requireNonNull(status, "status");
    }
}
