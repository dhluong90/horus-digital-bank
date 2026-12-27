package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Reads of our own orders to join to what the core shows (#322). Read only; every query carries the tenant and the customer. */
public interface OrderReferences {

    /**
     * What the customer sees of one order beside a core entry. {@code payeeName} is the masked payee, which
     * this port never fills: the reader adds it from {@code MaskedPayees}. {@code creditorAccountId} is the account number of an
     * ACCOUNT creditor.
     */
    record Brief(String paymentId, String paymentType, String status, String payeeName, String reference, String hubReference,
                 String endToEndId, String debtorAccountId, Money amount, Instant createdAt, Instant settledAt, String uetr, boolean hubPending,
                 String creditorAccountId) {

        public Brief withPayee(String maskedName) {
            return new Brief(paymentId, paymentType, status, maskedName, reference, hubReference, endToEndId, debtorAccountId, amount, createdAt,
                    settledAt, uetr, hubPending, creditorAccountId);
        }
    }

    /** Orders of the customer whose hub reference or return reference is one of the given references, by that reference. */
    Map<String, Brief> byReference(String tenantId, String partyId, Collection<String> references);

    /** Orders the hub has but that the core has not booked yet, for one account, newest first. */
    List<Brief> inProgress(String tenantId, String partyId, String accountId, int limit);
}
