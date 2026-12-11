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
    class HubDown extends RuntimeException {
        public HubDown(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The hub was reachable but did not answer in time ({@code 504} or a read timeout); nothing changed. */
    final class HubTimeout extends HubDown {
        public HubTimeout(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The answer of a proxy lookup ({@code lookupProxy}); "not found" covers "known but not name-checkable" too. */
    sealed interface ProxyAnswer permits ProxyFound, ProxyMissing, ProxyThrottled {
    }

    /** The proxy resolved: the hub's lookup reference, the masked name, the creditor's bank when the scheme gives it. */
    record ProxyFound(String hubLookupId, String maskedName, String bankCode, Instant expiresAt) implements ProxyAnswer {
    }

    /** The directory does not know the proxy, or cannot name-check it. */
    record ProxyMissing() implements ProxyAnswer {
    }

    /** The hub's own lookup limit was reached; {@code retryAfterSeconds} is null when the hub gave none. */
    record ProxyThrottled(Long retryAfterSeconds) implements ProxyAnswer {
    }

    /**
     * Resolves one proxy. The value is personal data: implementations never log it.
     *
     * @throws HubTimeout when the hub or the ACL answered too late
     * @throws HubDown    when the hub or the ACL is unavailable
     */
    ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue);

    SubmitOutcome submit(String tenantId, Instruction instruction);

    /** @throws HubDown when the hub or the ACL is unavailable */
    StatusAnswer status(String tenantId, String endToEndId);
}
