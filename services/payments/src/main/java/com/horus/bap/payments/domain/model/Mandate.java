package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * A GIRO direct-debit mandate as the bank's hub holds it, read through {@code payment-hub-acl} (#313, #314). Nothing here is a
 * ledger and nothing is stored in this service: the hub owns the mandate and decides every debit. A mandate has no expiry of its
 * own (D-117); only a request nobody answered lapses, at {@code requestExpiresAt}. {@code perDebitLimit} is set on approval and
 * never exceeds {@code requestedLimit} (D-112).
 *
 * @param suspended true while the debit account is frozen or restricted: the mandate stays ACTIVE but the hub refuses every debit
 * @param endedBy CUSTOMER, BILLER, BANK or EXPIRY once the mandate is REJECTED, CANCELLED or EXPIRED, otherwise null
 */
public record Mandate(String mandateId, long version, Status status, String customerId, String accountId, String billerId,
                      String billerName, String billerReference, Money requestedLimit, Money perDebitLimit, Instant requestedAt,
                      Instant requestExpiresAt, Instant decidedAt, String endedBy, boolean suspended) {

    public enum Status { PENDING_APPROVAL, ACTIVE, REJECTED, EXPIRED, CANCELLED }

    /** True when the request is still open to an answer: pending and not yet past the organisation's own expiry. */
    public boolean open(Instant now) {
        return status == Status.PENDING_APPROVAL && now.isBefore(requestExpiresAt);
    }
}
