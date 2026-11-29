package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The ledger service (hold, capture, account facts). Every write call is idempotent on its key. */
public interface LedgerGateway {

    /** Account snapshot returned by {@code GET /api/v1/accounts/{accountId}/facts}. */
    record AccountFacts(String accountId, String partyId, String currency, String status,
                        String productCode, List<String> restrictions) {
    }

    /** A hold, or the reason the ledger refused it. Technical failures throw {@link DownstreamUnavailableException}. */
    sealed interface HoldResult {
        record Held(String holdId, Instant expiresAt, boolean standIn) implements HoldResult {
            public Held(String holdId) {
                this(holdId, null, false);
            }
        }

        record Refused(String reasonCode, String reasonMessage) implements HoldResult {
        }
    }

    Optional<AccountFacts> accountFacts(String tenantId, String accountId);

    HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount);

    /** @return the journal id */
    String capture(String tenantId, String key, String holdId, String creditAccountId);
}
