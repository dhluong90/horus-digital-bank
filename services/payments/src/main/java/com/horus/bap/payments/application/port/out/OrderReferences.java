package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads of our own orders to join to what the core shows (#322). Read only; every query carries the tenant and the customer. */
public interface OrderReferences {

    /**
     * What the customer sees of one order beside a core entry. {@code payeeName} is the payee, which
     * this port never fills: the reader adds it from {@code MaskedPayees}. {@code creditorAccountId} is the account number of an
     * ACCOUNT creditor.
     */
    record Brief(String paymentId, String paymentType, String status, String payeeName, String reference, String hubReference,
                 String endToEndId, String debtorAccountId, Money amount, Instant createdAt, Instant settledAt, String uetr, boolean hubPending,
                 String creditorAccountId) {

        public Brief withPayee(String payee) {
            return new Brief(paymentId, paymentType, status, payee, reference, hubReference, endToEndId, debtorAccountId, amount, createdAt,
                    settledAt, uetr, hubPending, creditorAccountId);
        }
    }

    /** Orders of the customer whose hub reference or return reference is one of the given references, by that reference. */
    Map<String, Brief> byReference(String tenantId, String partyId, Collection<String> references);

    /** Orders the hub has but that the core has not booked yet, for one account, newest first. */
    List<Brief> inProgress(String tenantId, String partyId, String accountId, int limit);

    /** @param at when it stands in the activity: when it was made or, for a later date, the start of its day */
    record NotSent(Instant at, Brief payment) {
    }

    /** A place in the activity, newest first; the payment id orders payments of the same instant. */
    record Position(Instant at, String paymentId) {
    }

    /**
     * Payments of one account that the customer confirmed and that were not sent, newest first.
     *
     * @param before       only payments that come after this place
     * @param from         only payments at or after this instant
     * @param notConfirmed reason codes of orders that the customer cancelled or declined, which are left out
     */
    List<NotSent> notSent(String tenantId, String partyId, String accountId, Position before, Instant from, Set<String> notConfirmed, int limit);
}
