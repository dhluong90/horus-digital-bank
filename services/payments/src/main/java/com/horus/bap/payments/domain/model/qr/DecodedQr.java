package com.horus.bap.payments.domain.model.qr;

import com.horus.bap.commons.money.Money;
import java.util.Optional;

/**
 * What an SGQR (EMVCo merchant-presented) payload says. Personal and merchant data: never log it or put it in an error.
 *
 * @param proxyType      the PayNow proxy type in the payload ({@code MOBILE}, {@code UEN}), or {@link #UNSUPPORTED} when the payload
 *                       carries no PayNow account or another proxy type code
 * @param proxyValue     the proxy, or null when unsupported
 * @param merchantName   tag 59, or null
 * @param amount         the amount the QR fixes (tags 53 and 54), or null
 * @param reference      the reference the QR fixes (tag 62, bill number or reference label), or null
 * @param amountEditable false when the QR fixes an amount and marks it not editable
 */
public record DecodedQr(String proxyType, String proxyValue, String merchantName, Money amount, String reference,
                        boolean amountEditable) {

    /** The proxy type of a payload whose account the bank cannot resolve. */
    public static final String UNSUPPORTED = "UNSUPPORTED";

    public boolean proxySupported() {
        return !UNSUPPORTED.equals(proxyType);
    }

    public Optional<Money> fixedAmount() {
        return Optional.ofNullable(amount);
    }
}
