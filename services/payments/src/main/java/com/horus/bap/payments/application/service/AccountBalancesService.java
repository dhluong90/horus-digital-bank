package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.AccountBalancesUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountBalance;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * Reads each named account from the core in the caller's tenant and keeps those the customer owns. Nothing is stored and no
 * transaction is open while the core is called.
 */
public class AccountBalancesService implements AccountBalancesUseCase {

    private final CoreAccounts core;

    public AccountBalancesService(CoreAccounts core) {
        this.core = core;
    }

    @Override
    public List<AccountBalance> balances(String tenantId, String customerId, List<String> accountIds) {
        if (accountIds.size() > MAX_ACCOUNTS) {
            throw new IllegalArgumentException("at most " + MAX_ACCOUNTS + " account ids");
        }
        return new LinkedHashSet<>(accountIds).stream()
                .map(id -> core.balance(tenantId, id))
                .flatMap(Optional::stream)
                .filter(b -> b.ownedBy(customerId))
                .toList();
    }
}
