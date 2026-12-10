package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.AccountFactsUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountFacts;

/** Reads account facts from the core; the tenant is always the caller's. */
public class AccountFactsService implements AccountFactsUseCase {

    private final CoreAccounts core;

    public AccountFactsService(CoreAccounts core) {
        this.core = core;
    }

    @Override
    public AccountFacts facts(String tenantId, String accountId) {
        return core.facts(tenantId, accountId).orElseThrow(() -> new AccountNotFound(accountId));
    }
}
