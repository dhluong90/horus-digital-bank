package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** Customer service port: party payment facts, account relationships, payees, and alerts. */
public interface CustomerGateway {

    /** Customer facts needed for eligibility and routing decisions. */
    record PartyFacts(String partyId, String fullName, String status, String kycState,
                      String segment, boolean restricted, String channel) {
    }

    /** Party-to-account relationship and signing mandate snapshot. */
    record AccountRelationship(String partyId, String accountId, boolean linked,
                                      String relationshipType, String mandateType, boolean canDebit) {
    }

    /**
     * What the customer record says about one saved payee: where it is paid (an account with its bank, or a PayNow value) and whether it is
     * new; {@code newPayee} stays true until a payment confirmed with step-up was sent to it. The text never prints the destination.
     */
    record PayeeFacts(String payeeId, String partyId, boolean newPayee, String accountId, String bankCode, String proxyValue) {
        @Override
        public String toString() {
            return "PayeeFacts[payeeId=" + payeeId + ", newPayee=" + newPayee + "]";
        }
    }

    /** What leaves the bank for a customer: a general text. It has no field for an amount or a payee, so no sender can pass one on (D-162). */
    record AlertCommand(String partyId, String channel, String event, String template, String message,
                        String reference) {
    }

    /** Outcome of an alert dispatch returned by customer alerts. */
    record SentAlert(String alertId, String status) {
    }

    /**
     * Fetches payment eligibility facts for a party.
     *
     * @return party facts, or empty if the customer returns 404 ({@code PARTY_NOT_FOUND})
     */
    Optional<PartyFacts> partyFacts(String tenantId, String partyId);

    /** Fetches party ownership and debit mandate for an account. */
    AccountRelationship accountRelationship(String tenantId, String partyId, String accountId);

    /** Dispatches a payer notification alert idempotently using {@code Idempotency-Key}. */
    SentAlert sendAlert(String tenantId, String key, AlertCommand command);

    /**
     * Fetches a saved payee of the customer.
     *
     * @return the payee facts, or empty when customer does not know the payee ({@code 404})
     */
    Optional<PayeeFacts> payeeFacts(String tenantId, String partyId, String payeeId);
}
