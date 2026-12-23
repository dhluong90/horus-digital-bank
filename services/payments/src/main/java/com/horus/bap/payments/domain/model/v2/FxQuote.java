package com.horus.bap.payments.domain.model.v2;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A firm FX quote the hub gave for one overseas payment (M6, #333): bound to the customer, the debit account, the amount the
 * beneficiary receives and the service level, and taken by at most one order. {@code expiresAt} is the hub's word; a countdown on
 * a screen is display only.
 *
 * @param creditAmount    what the beneficiary receives, in the beneficiary's currency
 * @param convertedAmount {@code creditAmount} at {@code rate} in the debit currency, before any fee; what the corridor cap is read on
 * @param rate            the customer rate as a decimal string, never a floating-point number
 * @param paymentId       the order that took the quote; null while it is free
 */
public record FxQuote(String tenantId, String quoteId, String partyId, String debtorAccountId, String serviceLevel, String country,
                      Money creditAmount, Money convertedAmount, String rate, DisplayRate displayRate, List<FeeOption> options,
                      Instant quotedAt, Instant expiresAt, String paymentId) {

    public FxQuote {
        options = List.copyOf(options);
    }

    /** The rate in the direction the bank shows it (D-138): "1 US$ = S$1.3412" or "S$1 = Rs 62.1118". Display only. */
    public record DisplayRate(String baseCurrency, String quoteCurrency, String value) {
    }

    /**
     * One way to share the charges. {@code chargeBearer} is the hub's word (OUR, SHA, BEN); {@code orderBearer} is the same choice
     * as the order says it (DEBT, SHAR, CRED). {@code estimate} is true where the deductions of other banks are not known (BEN).
     */
    public record FeeOption(String chargeBearer, Money fee, Money total, boolean estimate) {

        public String orderBearer() {
            return switch (chargeBearer) {
                case "OUR" -> "DEBT";
                case "BEN" -> "CRED";
                default -> "SHAR";
            };
        }
    }

    public boolean expiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }

    public boolean taken() {
        return paymentId != null;
    }

    /** The option for the order's charge bearer (DEBT, SHAR or CRED), or empty when the quote does not offer it. */
    public Optional<FeeOption> optionFor(String orderBearer) {
        return options.stream().filter(o -> o.orderBearer().equals(orderBearer)).findFirst();
    }

    public FxQuote takenBy(String payment) {
        return new FxQuote(tenantId, quoteId, partyId, debtorAccountId, serviceLevel, country, creditAmount, convertedAmount, rate,
                displayRate, options, quotedAt, expiresAt, payment);
    }
}
