package com.horus.bap.paymentprocess.application.port.out;

import java.util.List;
import java.util.Optional;

/** Reads the facts of one account (status, product, restrictions) for account validation. Read only; nothing is held or posted. */
public interface AccountFactsGateway {

    record AccountFacts(String accountId, String partyId, String currency, String status,
                        String productCode, List<String> restrictions) {
    }

    /** Empty when the account does not exist. Technical failures throw {@link DownstreamUnavailableException}. */
    Optional<AccountFacts> accountFacts(String tenantId, String accountId);
}
