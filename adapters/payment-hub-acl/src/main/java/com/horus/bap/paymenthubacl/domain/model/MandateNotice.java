package com.horus.bap.paymenthubacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * What the hub tells the ACL about mandates: a request, a change or the answer to one collection. Each carries the hub message
 * id, the key of the inbox, so a notice received twice is one event (payment-hub.mandate.requested.v1, mandate.changed.v1 and
 * debit.advised.v1).
 */
public sealed interface MandateNotice {

    String hubMessageId();

    /** A biller asked the customer for a direct debit; the mandate is PENDING_APPROVAL. */
    record Requested(String hubMessageId, Mandate mandate) implements MandateNotice {
    }

    /**
     * @param change    APPROVED, LIMIT_CHANGED, REJECTED, CANCELLED or EXPIRED
     * @param changedBy CUSTOMER, BILLER, BANK or EXPIRY
     */
    record Changed(String hubMessageId, Mandate mandate, String change, String changedBy, Instant changedAt) implements MandateNotice {
    }

    /**
     * @param outcome       ACCEPTED or REFUSED
     * @param reasonCode    NO_MANDATE, LIMIT_EXCEEDED or INSUFFICIENT_FUNDS for a refusal, otherwise null
     * @param isoReasonCode MD01, AM14 or AM04 for a refusal, otherwise null
     * @param valueDate     the bank's business date of an accepted debit, otherwise null
     */
    record DebitAdvised(String hubMessageId, String debitId, Mandate mandate, Money amount, String outcome, String reasonCode,
                        String isoReasonCode, Instant advisedAt, java.time.LocalDate valueDate) implements MandateNotice {
    }
}
