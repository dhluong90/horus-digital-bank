package com.horus.bap.customerbff.application.service;

import com.horus.bap.customerbff.application.port.in.AccountsUseCase;
import com.horus.bap.customerbff.application.port.out.LedgerAccounts;
import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.List;

public class AccountsService implements AccountsUseCase {

    private final LedgerAccounts ledger;

    public AccountsService(LedgerAccounts ledger) {
        this.ledger = ledger;
    }

    @Override
    public List<AccountView> accounts(String tenantId, String customerId) {
        return ledger.accountsOf(tenantId, customerId);
    }
}
