package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.AccountBalance;
import java.util.List;

/** Balances of a customer's core accounts, read from the bank's core on every call and never stored (D-098). */
public interface AccountBalancesUseCase {

    /** The most account ids one query may name, as {@code BalanceQuery.accountIds.maxItems} in the contract. */
    int MAX_ACCOUNTS = 50;

    /**
     * The balances of the accounts in {@code accountIds} that the core says {@code customerId} owns, in the order asked.
     * Ids the core does not know or that another customer owns are left out. Throws {@code CoreUnavailable} when the core
     * cannot answer or does not answer every id within the query deadline; no partial or stale reply is given.
     */
    List<AccountBalance> balances(String tenantId, String customerId, List<String> accountIds);
}
