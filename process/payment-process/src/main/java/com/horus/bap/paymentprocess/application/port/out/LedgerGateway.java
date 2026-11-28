package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;

/** The ledger service (hold, capture). Every call is idempotent on its key. */
public interface LedgerGateway {

    /** A hold, or the reason the ledger refused it. Technical failures throw {@link DownstreamUnavailableException}. */
    sealed interface HoldResult {
        record Held(String holdId) implements HoldResult {
        }

        record Refused(String reasonCode, String reasonMessage) implements HoldResult {
        }
    }

    HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount);

    /** @return the journal id */
    String capture(String tenantId, String key, String holdId, String creditAccountId);
}
