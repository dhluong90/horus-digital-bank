package com.horus.bap.paymenthubacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * A GIRO direct-debit mandate as the hub holds it (libs/adapter-sdk/api/payment-hub-acl.yaml, schema Mandate). A mandate has no
 * expiry of its own (D-117); only a request that nobody answered lapses, at {@code requestExpiresAt}. {@code perDebitLimit} is
 * set on approval and never exceeds {@code requestedLimit} (D-112).
 *
 * @param suspended true while the debit account is frozen or restricted; set only by {@code applyAccountStateToMandates}
 * @param endedBy CUSTOMER, BILLER, BANK or EXPIRY once the mandate is REJECTED, CANCELLED or EXPIRED, otherwise null
 */
public record Mandate(String mandateId, long version, Status status, String customerId, String accountId, String billerId,
                      String billerName, String billerReference, Money requestedLimit, Money perDebitLimit, Instant requestedAt,
                      Instant requestExpiresAt, Instant decidedAt, String endedBy, boolean suspended,
                      String suspendedReason) {

    public enum Status {
        PENDING_APPROVAL, ACTIVE, REJECTED, EXPIRED, CANCELLED
    }

    public Mandate with(Status next, long newVersion, Money limit, Instant decided, String ended) {
        return new Mandate(mandateId, newVersion, next, customerId, accountId, billerId, billerName, billerReference, requestedLimit,
                limit, requestedAt, requestExpiresAt, decided, ended, suspended, suspendedReason);
    }

    /** Frozen or restricted debit account: the status stays, debits are refused (hub contract 1.2). */
    public Mandate withSuspension(long newVersion, boolean on, String reason) {
        return new Mandate(mandateId, newVersion, status, customerId, accountId, billerId, billerName, billerReference, requestedLimit,
                perDebitLimit, requestedAt, requestExpiresAt, decidedAt, endedBy, on, on ? reason : null);
    }
}
