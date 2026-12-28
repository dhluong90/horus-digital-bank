package com.horus.bap.payments.application.port.out;

import java.time.Instant;
import java.util.Optional;

/** The name checks of accounts at this bank (#744): the full holder name a customer was shown masked, by tenant, customer and account. */
public interface OwnBankNameChecks {

    /** Keeps the check in place of the customer's last one for this account. The name is personal data and is never logged. */
    void save(String tenantId, String partyId, String accountId, String registeredName, Instant checkedAt, Instant expiresAt);

    /** The full name of a check of this customer and account that still counts at {@code now}. */
    Optional<String> validName(String tenantId, String partyId, String accountId, Instant now);
}
