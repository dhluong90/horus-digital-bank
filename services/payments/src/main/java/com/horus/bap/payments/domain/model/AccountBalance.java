package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Objects;

/**
 * The balance of one core account as the core reports it, read through {@code core-acl} on every call (D-098). It is
 * passed on and never stored: the payments register holds no balances (D-080).
 *
 * @param accountId   core account id, for example 100-200001-1
 * @param ownerId     the owner as the core knows it (CIF); null when the core does not say, and then it matches nobody
 * @param productCode the core product, for example EVERYDAY or SAVINGS; null when the core does not say
 * @param currency    ISO 4217 code of the account
 * @param balance     the booked balance at the core
 * @param available   the balance less holds and liens at the core
 * @param asOf        when payments read it from the core
 */
public record AccountBalance(String accountId, String ownerId, String productCode, String currency, Money balance,
                             Money available, Instant asOf) {

    public AccountBalance {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(balance, "balance");
        Objects.requireNonNull(available, "available");
        Objects.requireNonNull(asOf, "asOf");
    }

    /** True only when the core names this customer as the owner. A blank owner or a blank customer never matches (#355). */
    public boolean ownedBy(String customerId) {
        return ownerId != null && !ownerId.isBlank() && customerId != null && !customerId.isBlank() && ownerId.equals(customerId);
    }
}
