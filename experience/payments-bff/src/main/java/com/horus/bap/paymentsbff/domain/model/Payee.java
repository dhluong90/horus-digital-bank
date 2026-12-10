package com.horus.bap.paymentsbff.domain.model;

import java.time.Instant;

/** A saved payee of the signed-in customer. */
public record Payee(String payeeId, String partyId, String name, String accountId, String bankCode, String proxyType, String proxyValue,
                    boolean thirdParty, Instant addedAt) {
}
