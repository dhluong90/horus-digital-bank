package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.LocalDate;

/** The bank's payment hub, through {@code payment-hub-acl}. Called outside any transaction. */
public interface PaymentHub {

    /** The canonical instruction; {@code paymentId} is the Idempotency-Key (D-082). */
    record Instruction(String paymentId, String endToEndId, String uetr, String serviceLevel, Money amount,
                       LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                       String creditorKind, String creditorAccountNumber, String creditorBankCode, String creditorName,
                       String proxyLookupId, String remittance, String holdReference) {
    }

    sealed interface SubmitOutcome permits Acknowledged, Refused, Unconfirmed, Unavailable {
    }

    /** {@code 202}: the hub has the order. */
    record Acknowledged(HubUpdate update) implements SubmitOutcome {
    }

    /** {@code 422}: the hub refused; final for this order. */
    record Refused(String reasonCode, String reasonMessage, String isoReasonCode, String hubReference) implements SubmitOutcome {
    }

    /** {@code 504} or no answer in time: the outcome is not known. */
    record Unconfirmed(String detail) implements SubmitOutcome {
    }

    /** {@code 503}: nothing was sent; the same call may be repeated. */
    record Unavailable(String detail) implements SubmitOutcome {
    }

    /** The answer of a status query. */
    record StatusAnswer(HubUpdate update, boolean finalStatus, boolean submissionSeen) {
    }

    /** The hub is down or did not answer; nothing changed. */
    final class HubDown extends RuntimeException {
        public HubDown(String message, Throwable cause) {
            super(message, cause);
        }
    }

    SubmitOutcome submit(String tenantId, Instruction instruction);

    /** @throws HubDown when the hub or the ACL is unavailable */
    StatusAnswer status(String tenantId, String endToEndId);
}
