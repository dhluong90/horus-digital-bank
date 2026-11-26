package com.horus.bap.paymentprocess.application.port.out;

import java.util.List;

/** The accounts of the signed-in customer, as the ledger sees them. */
public interface AccountDirectory {

    record OwnedAccount(String accountId, String currency) {
    }

    /** Reads with the customer's own token, so the ledger applies its ownership rule. Throws {@link DownstreamUnavailableException}. */
    List<OwnedAccount> accountsOf(String customerToken);
}
