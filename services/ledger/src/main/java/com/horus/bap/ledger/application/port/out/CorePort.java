package com.horus.bap.ledger.application.port.out;

import com.horus.bap.commons.money.Money;

/** The bank core as the ledger sees it (ADR-0004, subset of the twelve capabilities used by the POC). */
public interface CorePort {

    CoreAccount getAccount(String coreAccountId);

    /** Idempotent on {@code key}. */
    CoreHold placeHold(String key, String coreAccountId, Money amount, String reference);

    CoreHold releaseHold(String key, String coreHoldId);

    /** Idempotent on {@code key}: the same key returns the same posting and moves no money twice. */
    CorePosting postTransfer(String key, String debitCoreAccountId, String creditCoreAccountId, Money amount, String coreHoldId,
                             String reference);

    record CoreAccount(String coreAccountId, Money balance, Money availableBalance) {
    }

    record CoreHold(String coreHoldId, String status) {
    }

    record CorePosting(String postingId) {
    }

    /** The core did not answer or answered with a server error. Nothing is known to have happened. */
    class CoreUnavailableException extends RuntimeException {
        public CoreUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The core answered and refused, with its own code, for example CORE_INSUFFICIENT_FUNDS. */
    class CoreRejectedException extends RuntimeException {
        private final String code;

        public CoreRejectedException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
