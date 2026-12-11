package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;

/**
 * What an SGQR payload fixed for a lookup made from it (#293). The amount and reference are binding on the order that quotes the
 * lookup; the merchant name is shown to the customer and is never a name check. Personal and merchant data: never log it.
 *
 * @param resolvedMethod the profile method that resolved the proxy found in the payload (for example {@code PAYNOW_UEN})
 * @param merchantName   tag 59, or null
 * @param amount         the amount the QR fixes, or null when the customer chooses it
 * @param reference      the reference the QR fixes, or null
 */
public record QrFacts(String resolvedMethod, String merchantName, Money amount, String reference) {

    /** A fixed amount cannot be edited; a QR without one leaves the amount to the customer. */
    public boolean amountEditable() {
        return amount == null;
    }
}
