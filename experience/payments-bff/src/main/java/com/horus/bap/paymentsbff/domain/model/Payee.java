package com.horus.bap.paymentsbff.domain.model;

import java.time.Instant;

/**
 * A saved payee of the signed-in customer.
 *
 * @param newPayee true until the first payment to this payee was signed with step-up; the next payment then asks "Confirm it's you"
 */
public record Payee(String payeeId, String partyId, String name, String accountId, String bankCode, String proxyType, String proxyValue,
                    boolean thirdParty, Instant addedAt, boolean newPayee) {

    public Payee(String payeeId, String partyId, String name, String accountId, String bankCode, String proxyType, String proxyValue,
                 boolean thirdParty, Instant addedAt) {
        this(payeeId, partyId, name, accountId, bankCode, proxyType, proxyValue, thirdParty, addedAt, true);
    }
}
