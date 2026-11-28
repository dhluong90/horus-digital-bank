package com.horus.bap.ledger.domain.model;

/** Per-tenant mapping of a payment rail/event posting scheme to general ledger account codes (W45). */
public record PostingScheme(String tenantId, String scheme, String debitGlCode, String creditGlCode,
                            String debitCoreAccountId, String creditCoreAccountId) {

    public PostingScheme {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (scheme == null || scheme.isBlank()) {
            throw new IllegalArgumentException("scheme must not be blank");
        }
        if (debitGlCode == null || debitGlCode.isBlank()) {
            throw new IllegalArgumentException("debitGlCode must not be blank");
        }
        if (creditGlCode == null || creditGlCode.isBlank()) {
            throw new IllegalArgumentException("creditGlCode must not be blank");
        }
        debitCoreAccountId = (debitCoreAccountId == null || debitCoreAccountId.isBlank()) ? null : debitCoreAccountId;
        creditCoreAccountId = (creditCoreAccountId == null || creditCoreAccountId.isBlank()) ? null : creditCoreAccountId;
    }

    public boolean requiresCustomerDebitAccount() {
        return debitCoreAccountId == null;
    }

    public boolean requiresCustomerCreditAccount() {
        return creditCoreAccountId == null;
    }
}
