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
     * Fetches payment eligibility facts for a party.
     *
     * @return party facts, or empty if the customer returns 404 ({@code PARTY_NOT_FOUND})
     */
    Optional<PartyFacts> partyFacts(String tenantId, String partyId);

    /** Fetches party ownership and debit mandate for an account. */
    AccountRelationship accountRelationship(String tenantId, String partyId, String accountId);
}
