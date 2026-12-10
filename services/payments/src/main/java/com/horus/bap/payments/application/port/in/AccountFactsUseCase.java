package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.AccountFacts;

/** Account facts for payment validation, read from the bank's core. */
public interface AccountFactsUseCase {

    /** Throws {@code AccountNotFound} when the core does not know the account in this tenant. */
    AccountFacts facts(String tenantId, String accountId);
}
