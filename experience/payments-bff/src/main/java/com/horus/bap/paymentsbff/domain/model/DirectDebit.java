package com.horus.bap.paymentsbff.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * A GIRO direct debit (eDDA mandate) of the signed-in customer, as payments read it from the hub. {@code cancelling} is true while a
 * cancel the customer asked for is not yet confirmed; {@code suspended} while the debit account is frozen or restricted.
 */
public record DirectDebit(String mandateId, String status, String accountId, String billerId, String billerName, String billerReference,
                          Amount requestedLimit, Amount perDebitLimit, Instant requestedAt, Instant requestExpiresAt, Instant decidedAt,
                          String endedBy, boolean suspended, boolean cancelling, List<Debit> recentDebits) {

    /** Money as the channel contract has it: currency and integer minor units. */
    public record Amount(String currency, long amountMinor) {
    }

    /** One collection the hub advised. {@code disputeClaim}: it was in flight as the customer cancelled, and stands. */
    public record Debit(String debitId, Amount amount, String outcome, String reasonCode, boolean disputeClaim, Instant advisedAt) {
    }
}
