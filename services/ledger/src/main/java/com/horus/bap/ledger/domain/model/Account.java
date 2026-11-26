package com.horus.bap.ledger.domain.model;

/** A customer account of the sub-ledger, mapped to one core account. The core owns the balance (model E). */
public record Account(String tenantId, String accountId, String partyId, String coreAccountId, String name,
                      String maskedNumber, String currency) {
}
