package com.horus.bap.customer.domain.model;

import java.time.Instant;

/**
 * Saved beneficiary payee and cooling-off facts owned by customer domain (W18, W91a, #294).
 *
 * @param firstPaidAt when the customer's first payment to this payee was signed with step-up; null while the payee is still new
 */
public record Payee(String tenantId, String payeeId, String partyId, String name, String accountId,
                    String bankCode, String proxyType, String proxyValue, boolean thirdParty, Instant addedAt, Instant firstPaidAt) {

    public Payee {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (payeeId == null || payeeId.isBlank()) {
            throw new IllegalArgumentException("payeeId must not be blank");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }

    public Payee(String tenantId, String payeeId, String partyId, String name, String accountId,
                 String bankCode, String proxyType, String proxyValue, boolean thirdParty, Instant addedAt) {
        this(tenantId, payeeId, partyId, name, accountId, bankCode, proxyType, proxyValue, thirdParty, addedAt, null);
    }

    /** True until the first payment to this payee has been signed. */
    public boolean isNew() {
        return firstPaidAt == null;
    }

    /** Where the money goes, as one key: {@code bankCode:accountId} or {@code PROXYTYPE:value}. */
    public String targetKey() {
        return targetKey(accountId, bankCode, proxyType, proxyValue);
    }

    public static String targetKey(String accountId, String bankCode, String proxyType, String proxyValue) {
        if (proxyType != null && !proxyType.isBlank()) {
            return proxyType + ":" + proxyValue;
        }
        return (bankCode == null || bankCode.isBlank() ? "" : bankCode + ":") + accountId;
    }
}
