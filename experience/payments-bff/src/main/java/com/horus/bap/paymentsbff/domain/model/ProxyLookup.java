package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** A name check as the app may see it: the masked name and an opaque id, never an account number or bank code. */
public record ProxyLookup(String lookupId, String method, String proxyType, String proxyValueMasked, String payeeNameMasked, boolean onUs,
                          String status, Qr qr, Instant expiresAt, Instant createdAt, Instant confirmedAt, String partyId) {

    public record Qr(String resolvedMethod, String merchantName, Money amount, String reference, boolean amountEditable) {
    }
}
