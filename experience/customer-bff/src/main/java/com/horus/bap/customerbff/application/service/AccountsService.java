package com.horus.bap.customerbff.application.service;

import com.horus.bap.customerbff.application.port.in.AccountsUseCase;
import com.horus.bap.customerbff.application.port.out.AccountBalances;
import com.horus.bap.customerbff.application.port.out.AccountBalances.Balance;
import com.horus.bap.customerbff.application.port.out.CustomerAccounts;
import com.horus.bap.customerbff.domain.model.AccountNaming;
import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.ArrayList;
import java.util.List;

/**
 * The customer's accounts: the list from the customer relationships, the balances from payments, which reads them from the
 * bank's core (D-098). Only accounts the core says the customer owns are shown.
 */
public class AccountsService implements AccountsUseCase {

    private final CustomerAccounts customers;
    private final AccountBalances balances;
    private final AccountNaming naming;

    public AccountsService(CustomerAccounts customers, AccountBalances balances, AccountNaming naming) {
        this.customers = customers;
        this.balances = balances;
        this.naming = naming;
    }

    @Override
    public List<AccountView> accounts(String tenantId, String customerId) {
        List<String> ids = customers.accountIdsOf(tenantId, customerId).stream().distinct().toList();
        List<AccountView> views = new ArrayList<>();
        int step = balances.maxPerCall();
        for (int from = 0; from < ids.size(); from += step) {
            for (Balance b : balances.balancesOf(tenantId, customerId, ids.subList(from, Math.min(ids.size(), from + step)))) {
                views.add(new AccountView(b.accountId(), naming.nameOf(b.productCode(), b.accountId()),
                        naming.maskedNumber(b.accountId()), b.balance(), b.available()));
            }
        }
        return views;
    }
}
