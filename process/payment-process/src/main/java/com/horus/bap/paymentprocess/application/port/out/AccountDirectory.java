package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** Whether an account belongs to the signed-in customer, as the bank's core sees it (D-080). */
public interface AccountDirectory {

    record OwnedAccount(String accountId, String currency) {
    }

    /**
     * The account when it exists and the core names this customer as its owner; empty when it does not exist or belongs to
     * someone else. Throws {@link DownstreamUnavailableException}.
     */
    Optional<OwnedAccount> ownedAccount(String tenantId, String customerId, String accountId);
}
