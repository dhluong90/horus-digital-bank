package com.horus.bap.payments.domain.model;

import java.util.List;

/**
 * The facts of one core account that a payment needs before it is accepted: owner, product, currency, status and
 * restrictions. Read from the bank's core through {@code core-acl} (D-080); no balance is kept or passed on.
 *
 * @param accountId    core account id, for example 100-200001-1
 * @param partyId      the owner as the core knows it (CIF); null when the core does not say
 * @param productCode  the core product, for example EVERYDAY or SAVINGS; null when the core does not say
 * @param currency     ISO 4217 code of the account
 * @param status       ACTIVE, DORMANT, RESTRICTED or CLOSED
 * @param restrictions restrictions the core reports, for example DEBIT_BLOCKED
 */
public record AccountFacts(String accountId, String partyId, String productCode, String currency, String status,
                           List<String> restrictions) {

    public AccountFacts {
        restrictions = restrictions == null ? List.of() : List.copyOf(restrictions);
    }
}
