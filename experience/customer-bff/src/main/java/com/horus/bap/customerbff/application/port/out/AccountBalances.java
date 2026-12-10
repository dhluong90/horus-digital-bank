package com.horus.bap.customerbff.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.List;

/** Balances of the customer's core accounts, read through {@code payments}, which reads the bank's core (D-098). */
public interface AccountBalances {

    /**
     * The balances of those of {@code accountIds} that the core says the customer owns; ids it does not know or another
     * customer owns are left out. At most {@code maxPerCall} ids per call.
     *
     * @throws AccountsUnavailableException when payments or the core behind it does not answer
     */
    List<Balance> balancesOf(String tenantId, String customerId, List<String> accountIds);

    /** The most ids one call may name: {@code BalanceQuery.accountIds.maxItems} of the payments contract. */
    int maxPerCall();

    /**
     * @param accountId   core account id
     * @param productCode core product, for example EVERYDAY; null when the core does not say
     * @param balance     booked balance at the core
     * @param available   balance less holds at the core
     */
    record Balance(String accountId, String productCode, Money balance, Money available) {
    }
}
