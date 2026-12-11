package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.AccountBalance;
import com.horus.bap.payments.domain.model.AccountHolder;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.util.Optional;

/** Account reads from the bank's core through {@code core-acl} (D-080). Read only; called outside any transaction. */
public interface CoreAccounts {

    /** Empty when the core does not know the account in this tenant. Throws {@link CoreUnavailable} when the core cannot answer. */
    Optional<AccountFacts> facts(String tenantId, String accountId);

    /**
     * The balance and owner of one account as the core reports them, for the balances query (D-098). Empty when the core does
     * not know the account in this tenant. Throws {@link CoreUnavailable} when the core cannot answer.
     */
    Optional<AccountBalance> balance(String tenantId, String accountId);

    /**
     * The holder's name and the standing of one account, for the own-bank name check (#370). The name is personal data: never log
     * it. Empty when the core does not know the account in this tenant. Throws {@link CoreUnavailable} when the core cannot answer.
     */
    Optional<AccountHolder> holder(String tenantId, String accountId);

    /** The core or {@code core-acl} did not answer, or answered with a server error; a retry may succeed. */
    final class CoreUnavailable extends RuntimeException {
        public CoreUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
