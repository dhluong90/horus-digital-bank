package com.horus.bap.payments.application.port.out;

import java.util.Optional;

/**
 * The customer's saved payees in {@code customer} (ADR-0009, #294). payments asks whether a payment is the first to a payee, so that
 * the first payment to a payee always needs the customer's step-up, keyed by the payee and not by the account number. The calls use
 * payments' own service token and name the customer in the on-behalf header.
 */
public interface PayeeRegistry {

    /** What the customer record says about one payee. {@code newPayee} stays true until a payment signed with step-up was sent to it. */
    record PayeeRecord(String payeeId, String partyId, String accountId, String bankCode, String proxyType, String proxyValue,
                       boolean newPayee) {
    }

    /** Empty when the payee is unknown. @throws Unavailable when customer cannot be asked. */
    Optional<PayeeRecord> find(String tenantId, String partyId, String payeeId);

    /** Remembers that a payment signed with step-up was sent to this payee. Idempotent; the key is stable per order. @throws Unavailable */
    void recordFirstPayment(String tenantId, String partyId, String payeeId, String idempotencyKey);

    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** No registry: every payee is unknown, so a payment that names one is a first payment (the strictest answer). */
    PayeeRegistry NONE = new PayeeRegistry() {
        @Override
        public Optional<PayeeRecord> find(String tenantId, String partyId, String payeeId) {
            return Optional.empty();
        }

        @Override
        public void recordFirstPayment(String tenantId, String partyId, String payeeId, String idempotencyKey) {
        }
    };
}
