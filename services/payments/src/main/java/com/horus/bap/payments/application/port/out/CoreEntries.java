package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The booked entries of a core account, read through {@code core-acl} (D-090, DB-Q-08). Nothing is copied or cached here. Called
 * outside any transaction.
 */
public interface CoreEntries {

    record Entry(String entryId, String accountId, String direction, Money amount, String entryType, LocalDate bookingDate,
                 LocalDate valueDate, Instant postedAt, String reference, String endToEndId, String counterpartyNameMasked,
                 String payerNote, String description) {
    }

    record Page(List<Entry> data, String nextCursor, boolean hasNext, LocalDate earliestAvailableDate) {
    }

    /**
     * @param customerId the customer the read is for; core-acl answers 404 for an account that is not theirs
     * @return empty when the core does not know the account for this customer
     * @throws CoreAccounts.CoreUnavailable when the core cannot answer; the caller shows "unavailable", never a stale copy
     */
    Optional<Page> list(String tenantId, String customerId, String accountId, LocalDate from, String reference, String cursor, int limit);
}
