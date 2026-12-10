package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import java.util.Optional;

/**
 * Account ownership from the core's account facts, read through {@code payments} (D-080): an account is the customer's when
 * the core names the customer as its owner. One read per account; the core has no list of a customer's accounts here.
 * A missing or blank owner on either side is never a match, so a core that answers {@code ""} fails closed.
 */
public class RestAccountDirectory implements AccountDirectory {

    private final AccountFactsGateway facts;

    public RestAccountDirectory(AccountFactsGateway facts) {
        this.facts = facts;
    }

    @Override
    public Optional<OwnedAccount> ownedAccount(String tenantId, String customerId, String accountId) {
        return facts.accountFacts(tenantId, accountId)
                .filter(f -> !isBlank(customerId) && !isBlank(f.partyId()) && customerId.equals(f.partyId()))
                .map(f -> new OwnedAccount(f.accountId(), f.currency()));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
