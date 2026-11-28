package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;
import java.util.List;

/** A customer account of the sub-ledger, mapped to one core account. The core owns the balance (model E). */
public record Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                      String maskedNumber, String currency, String status, String productCode,
                      List<String> restrictions, Money dailyLimit, Money perTxLimit) {

    public Account {
        status = (status == null || status.isBlank()) ? "ACTIVE" : status;
        productCode = (productCode == null || productCode.isBlank()) ? "EVERYDAY" : productCode;
        restrictions = restrictions == null ? List.of() : List.copyOf(restrictions);
    }

    public Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                   String maskedNumber, String currency, String status, String productCode, List<String> restrictions) {
        this(tenantId, accountId, partyId, coreAccountId, name, maskedNumber, currency, status, productCode, restrictions,
                null, null);
    }

    public Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                   String maskedNumber, String currency) {
        this(tenantId, accountId, partyId, coreAccountId, name, maskedNumber, currency, "ACTIVE", "EVERYDAY", List.of(),
                null, null);
    }
}
