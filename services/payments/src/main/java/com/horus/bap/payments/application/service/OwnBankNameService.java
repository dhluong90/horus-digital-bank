package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.OwnBankNameUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountHolder;
import com.horus.bap.payments.domain.model.HolderNameMask;
import java.util.Optional;

/**
 * Shows the holder of a payable account at this bank. It shares the party's lookup budget with the proxy lookup, so a
 * customer cannot walk through account numbers faster than through proxies. An unknown account and an account that cannot be
 * paid take the same path and give the same refusal; the name is masked here (first word in full, later words as first letter and ***) and never logged.
 */
public class OwnBankNameService implements OwnBankNameUseCase {

    private final CoreAccounts core;
    private final ProxyLookupUseCase budget;
    private final OwnBankNamePolicy policy;

    public OwnBankNameService(CoreAccounts core, ProxyLookupUseCase budget, OwnBankNamePolicy policy) {
        this.core = core;
        this.budget = budget;
        this.policy = policy;
    }

    @Override
    public HolderName holderName(String tenantId, String partyId, String accountId) {
        budget.spendLookupBudget(tenantId, partyId);
        Optional<AccountHolder> holder = core.holder(tenantId, accountId.trim());
        boolean shown = holder.filter(h -> h.holderName() != null && !h.holderName().isBlank())
            .filter(h -> policy.payable(h.status(), h.restrictions()))
            .isPresent();
        if (!shown) {
            throw new OwnBankNameUnavailable();
        }
        AccountHolder h = holder.get();
        return new HolderName(h.accountId(), HolderNameMask.mask(h.holderName()));
    }
}
