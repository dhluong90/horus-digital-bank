package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.OwnBankNameUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.OwnBankNameChecks;
import com.horus.bap.payments.domain.model.AccountHolder;
import com.horus.bap.payments.domain.model.HolderNameMask;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Shows the holder of a payable account at this bank. It shares the party's lookup budget with the proxy lookup, so a
 * customer cannot walk through account numbers faster than through proxies. An unknown account and an account that cannot be
 * paid take the same path and give the same refusal; the name is masked here (first word in full, later words as first letter and ***) and never logged.
 * The full name is kept as the customer's name check, for the payment that follows (#744).
 */
public class OwnBankNameService implements OwnBankNameUseCase {

    private final CoreAccounts core;
    private final ProxyLookupUseCase budget;
    private final OwnBankNamePolicy policy;
    private final OwnBankNameChecks checks;
    private final Duration validity;
    private final Clock clock;

    /** @param validity how long a name check counts, the same as a PayNow name check */
    public OwnBankNameService(CoreAccounts core, ProxyLookupUseCase budget, OwnBankNamePolicy policy, OwnBankNameChecks checks,
                              Duration validity, Clock clock) {
        this.checks = checks;
        this.validity = validity;
        this.clock = clock;
        this.core = core;
        this.budget = budget;
        this.policy = policy;
    }

    @Override
    public HolderName holderName(String tenantId, String partyId, String accountId) {
        budget.spendLookupBudget(tenantId, partyId);
        AccountHolder h = payable(tenantId, accountId.trim());
        Instant now = clock.instant();
        // Kept under the account as the customer named it: the payment that follows names it the same way.
        checks.save(tenantId, partyId, accountId.trim(), h.holderName().strip(), now, now.plus(validity));
        return new HolderName(h.accountId(), HolderNameMask.mask(h.holderName()));
    }

    @Override
    public RegisteredName registeredName(String tenantId, String partyId, String accountId, KnownAs knownAs) {
        String account = accountId.trim();
        if (knownAs != null) {
            budget.spendKnownPayeeRead(tenantId, knownAs);
        }
        String checked = checks.validName(tenantId, partyId, account, clock.instant()).orElse(null);
        if (checked != null) {
            return new RegisteredName(account, checked);
        }
        if (knownAs == null) {
            throw new NameCheckRequired();
        }
        return new RegisteredName(account, payable(tenantId, account).holderName().strip());
    }

    private AccountHolder payable(String tenantId, String accountId) {
        return core.holder(tenantId, accountId)
            .filter(h -> h.holderName() != null && !h.holderName().isBlank())
            .filter(h -> policy.payable(h.status(), h.restrictions()))
            .orElseThrow(OwnBankNameUnavailable::new);
    }
}
