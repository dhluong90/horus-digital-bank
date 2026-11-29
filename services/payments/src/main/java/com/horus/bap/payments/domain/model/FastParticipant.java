package com.horus.bap.payments.domain.model;

/** Singapore FAST participant bank and its account number format rules (W13). */
public record FastParticipant(
    String bankCode,
    String bankName,
    String bic,
    String accountFormatRegex,
    int minLength,
    int maxLength,
    boolean active
) {

    public FastParticipant {
        if (bankCode == null || bankCode.isBlank()) {
            throw new IllegalArgumentException("bankCode is required");
        }
        if (bankName == null || bankName.isBlank()) {
            throw new IllegalArgumentException("bankName is required");
        }
        if (bic == null || bic.isBlank()) {
            throw new IllegalArgumentException("bic is required");
        }
        if (accountFormatRegex == null || accountFormatRegex.isBlank()) {
            throw new IllegalArgumentException("accountFormatRegex is required");
        }
        if (minLength <= 0 || maxLength < minLength) {
            throw new IllegalArgumentException("minLength must be positive and <= maxLength");
        }
    }
}
