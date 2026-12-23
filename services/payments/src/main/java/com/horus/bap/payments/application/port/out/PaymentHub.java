package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** The bank's payment hub, through {@code payment-hub-acl}. Called outside any transaction. */
public interface PaymentHub {

    /** The canonical instruction; {@code paymentId} is the Idempotency-Key (D-082). */
    record Instruction(String paymentId, String endToEndId, String uetr, String serviceLevel, Money amount,
                       LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                       String creditorKind, String creditorAccountNumber, String creditorBankCode, String creditorName,
                       String proxyLookupId, String remittance, String holdReference, Overseas overseas) {

        /** A domestic instruction: no FX quote, no overseas beneficiary. */
        public Instruction(String paymentId, String endToEndId, String uetr, String serviceLevel, Money amount,
                           LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                           String creditorKind, String creditorAccountNumber, String creditorBankCode, String creditorName,
                           String proxyLookupId, String remittance, String holdReference) {
            this(paymentId, endToEndId, uetr, serviceLevel, amount, requestedExecutionDate, validUntil, debtorAccountId, debtorName,
                    creditorKind, creditorAccountNumber, creditorBankCode, creditorName, proxyLookupId, remittance, holdReference, null);
        }
    }

    /**
     * What an overseas order adds to the instruction (M6): the firm quote it was confirmed on, the customer the quote is bound to, the
     * purpose when the corridor asked, the charge bearer as the hub says it (DEBT, CRED, SHAR) and, for a SWIFT beneficiary, the IBAN,
     * BIC and address. The instruction's {@code amount} is then what the beneficiary receives, as the quote was taken for it.
     */
    record Overseas(String fxQuoteId, String customerId, String purposeCode, String chargeBearer, String iban, String bic,
                    Map<String, Object> address) {
    }

    /** The question of a firm quote: the amount the beneficiary receives and the account and customer it is for. */
    record QuoteRequest(String serviceLevel, Money amount, String debitCurrency, String customerId, String debtorAccountId) {
    }

    sealed interface QuoteOutcome permits Quoted, QuoteRefused {
    }

    /** {@code 200}: a firm quote; {@code expiresAt} is the hub's clock. */
    record Quoted(HubQuote quote) implements QuoteOutcome {
    }

    /** {@code 422}: the hub will not quote ({@code FX_PAIR_NOT_SUPPORTED}, {@code CORRIDOR_CAP_EXCEEDED}, ...). */
    record QuoteRefused(String code, String detail) implements QuoteOutcome {
    }

    /** The hub's quote in the shape payments keeps it. */
    record HubQuote(String quoteId, String serviceLevel, Money amount, String rate, Money convertedAmount,
                    List<FxQuote.FeeOption> feeOptions, FxQuote.DisplayRate displayRate, Instant quotedAt, Instant expiresAt) {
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

    /**
     * The proxy resolved: the hub's lookup reference, the masked name, the creditor's bank when the scheme gives it. The
     * {@code registeredName} is the scheme's registered account name when the hub returns it; it is for screening only, is never
     * shown to the customer, never logged, and is {@code null} when the hub gave none.
     */
    record ProxyFound(String hubLookupId, String maskedName, String bankCode, Instant expiresAt, String registeredName)
            implements ProxyAnswer {
        public ProxyFound(String hubLookupId, String maskedName, String bankCode, Instant expiresAt) {
            this(hubLookupId, maskedName, bankCode, expiresAt, null);
        }

        @Override
        public String toString() {
            return "ProxyFound[hubLookupId=" + hubLookupId + ", bankCode=" + bankCode + ", expiresAt=" + expiresAt + "]";
        }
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

    /**
     * Asks for a firm FX quote (M6, #333). A query: nothing is held at the hub for the customer until an order takes the quote.
     *
     * @throws HubTimeout when the hub or the ACL answered too late
     * @throws HubDown    when the hub or the ACL is unavailable
     */
    default QuoteOutcome requestFxQuote(String tenantId, QuoteRequest request) {
        throw new UnsupportedOperationException("this hub client cannot quote");
    }

    /** @throws HubDown when the hub or the ACL is unavailable */
    StatusAnswer status(String tenantId, String endToEndId);
}
