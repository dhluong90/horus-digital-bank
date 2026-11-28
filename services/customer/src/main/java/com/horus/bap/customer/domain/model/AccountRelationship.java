package com.horus.bap.customer.domain.model;

/** Party-to-account ownership and signing mandate lookup result (W11). */
public record AccountRelationship(String tenantId, String partyId, String accountId, boolean linked,
                                  String relationshipType, String mandateType, boolean canDebit) {

    public AccountRelationship {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId must not be blank");
        }
        if (accountId == null || accountId.isBlank()) {
            throw new IllegalArgumentException("accountId must not be blank");
        }
        relationshipType = (relationshipType == null || relationshipType.isBlank()) ? "NONE" : relationshipType;
        mandateType = (mandateType == null || mandateType.isBlank()) ? "NONE" : mandateType;
    }

    public static AccountRelationship unlinked(String tenantId, String partyId, String accountId) {
        return new AccountRelationship(tenantId, partyId, accountId, false, "NONE", "NONE", false);
    }
}
