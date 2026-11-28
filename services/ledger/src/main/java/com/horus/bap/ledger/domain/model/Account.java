package com.horus.bap.ledger.domain.model;

import java.util.List;

/** A customer account of the sub-ledger, mapped to one core account. The core owns the balance (model E). */
public record Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                      String maskedNumber, String currency, String status, String productCode, List<String> restrictions) {

    public Account {
        status = (status == null || status.isBlank()) ? "ACTIVE" : status;
        productCode = (productCode == null || productCode.isBlank()) ? "EVERYDAY" : productCode;
        restrictions = restrictions == null ? List.of() : List.copyOf(restrictions);
    }

    public Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                   String maskedNumber, String currency) {
        this(tenantId, accountId, partyId, coreAccountId, name, maskedNumber, currency, "ACTIVE", "EVERYDAY", List.of());
    }
}
