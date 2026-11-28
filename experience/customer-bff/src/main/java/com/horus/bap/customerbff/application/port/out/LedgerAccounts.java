package com.horus.bap.customerbff.application.port.out;

import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.List;

/** The customer's accounts and balances, read at the ledger with the customer's own token. */
public interface LedgerAccounts {

    /** @throws LedgerUnavailableException when the ledger or the bank core behind it does not answer */
    List<AccountView> accountsOf(String tenantId, String customerId);

    class LedgerUnavailableException extends RuntimeException {
        public LedgerUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
