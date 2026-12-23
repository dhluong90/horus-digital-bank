package com.horus.bap.customer.domain.screening;

/**
 * One active control on a party. A hold is released only by its own source (a case id, or another control such as fraud).
 *
 * @param sourceType CASE, LEGACY, or another control; with sourceId it names who may release the hold
 */
public record Hold(String holdId, String partyId, HoldKind kind, String sourceType, String sourceId) {

    public static final String CASE = "CASE";

    public boolean ownedByCase(String caseId) {
        return CASE.equals(sourceType) && caseId.equals(sourceId);
    }
}
