package com.horus.bap.customer.application.port.in;

import com.horus.bap.customer.domain.model.Payee;
import java.time.Instant;

/**
 * A customer's own payee list, changed only with a one-time step-up. The customer is always the caller; a payee of someone else
 * is "not found", the same as an unknown id.
 */
public interface PayeeUseCase {

    /** What iam answered when the step-up was spent: kept in the audit, never the token. */
    record Spent(String authorisationRef, String authMethod, Instant verifiedAt) {
    }

    record Add(String tenantId, String partyId, String name, String accountId, String bankCode, String proxyType, String proxyValue,
               String correlationId) {
        /** Blank means absent and edge blanks go, so the facts the customer approves are the facts that are stored. */
        public Add {
            name = clean(name);
            accountId = clean(accountId);
            bankCode = clean(bankCode);
            proxyType = clean(proxyType);
            proxyValue = clean(proxyValue);
        }

        private static String clean(String v) {
            return v == null || v.isBlank() ? null : v.strip();
        }
    }

    /** Shape checks that run before a step-up is spent; throws {@code PayeeRefused}. */
    void validate(Add c);

    void validateRename(String newName);

    Payee add(Add c, Spent spent);

    /** An unknown id or another customer's payee answers {@code NotFound}. */
    Payee rename(String tenantId, String partyId, String payeeId, String newName, Spent spent, String correlationId);

    Payee delete(String tenantId, String partyId, String payeeId, Spent spent, String correlationId);

    /** Remembers that a payment to this payee was signed with step-up. Idempotent: the first time wins. */
    Payee recordFirstPayment(String tenantId, String partyId, String payeeId, String correlationId);
}
