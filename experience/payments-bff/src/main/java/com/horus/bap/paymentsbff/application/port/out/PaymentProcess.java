package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;

/** The payment-process service one layer below. It is called with this service's own token and the customer named in a verified header; the customer's token is never forwarded (#48). */
public interface PaymentProcess {

    Started start(String tenantId, String customerId, String idempotencyKey, Start command);

    Optional<PaymentStatus> find(String tenantId, String customerId, String paymentId);

    /** What became of a request key of this customer's start: a payment (STARTED), a first request still running, or nothing. */
    enum RequestKeyState { STARTED, IN_PROGRESS, NONE }

    /** {@code paymentId} is set only when STARTED. */
    record RequestKeyRead(RequestKeyState state, String paymentId) {
    }

    /** Never throws for an unknown key: that is NONE. A failure to ask is {@link Unavailable} or {@link Refused}, which means "not known yet". */
    RequestKeyRead readRequestKey(String tenantId, String customerId, String requestKey);

    /**
     * Hands the customer's one-time step-up token to the payment waiting in PENDING_AUTH. The process passes it to payments, which
     * spends it at iam; this service never calls iam consume. Refusals: 404 PAYMENT_NOT_FOUND, 409 PAYMENT_NOT_PENDING or
     * DEVICE_NOT_ALLOWED_YET (this device is too new for a payment another one started),
     * 422 STEP_UP_INVALID (not a token), 503 STEP_UP_UNAVAILABLE.
     */
    void sendStepUpToken(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken, String deviceId);

    /**
     * Hands the customer's answer to the repeat-payment warning to the payment waiting for it (#303): true sends it on, false ends it
     * without sending. Called with a token exchanged for the customer's (ADR-0011); the customer is never named in a header. Refusals:
     * 404 PAYMENT_NOT_FOUND (also another customer's payment), 409 PAYMENT_NOT_WAITING (already answered, ended or never flagged),
     * 503 SERVICE_UNAVAILABLE (the exchange failed; nothing was sent).
     */
    void answerDuplicate(String tenantId, String customerId, String idempotencyKey, String paymentId, boolean confirmed);

    /**
     * The customer's own payments that are held for a call-back, newest first (#304). Called with a token exchanged for the customer's
     * (ADR-0011); the customer is never named in a header. 503 SERVICE_UNAVAILABLE when the exchange fails: nothing is listed.
     */
    com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer listHeld(String tenantId, String customerId);

    /** The creditor as payment-process stores it, unmasked. For the step-up binding only; never returned to the app. */
    record StoredCreditor(String accountNumber, String bankCode, String proxyLookupId, String creditorRef,
                          com.horus.bap.paymentsbff.domain.model.OverseasView overseas, String billerCode) {
        public StoredCreditor(String accountNumber, String bankCode, String proxyLookupId, String creditorRef,
                              com.horus.bap.paymentsbff.domain.model.OverseasView overseas) {
            this(accountNumber, bankCode, proxyLookupId, creditorRef, overseas, null);
        }

        public StoredCreditor(String accountNumber, String bankCode, String proxyLookupId) {
            this(accountNumber, bankCode, proxyLookupId, null, null, null);
        }

        public StoredCreditor(String accountNumber, String bankCode) {
            this(accountNumber, bankCode, null, null, null, null);
        }

        /** The keyed digest of a beneficiary abroad (ADR-0014) is a binding secret: it is never printed, logged or returned. */
        @Override
        public String toString() {
            return "StoredCreditor[bankCode=" + bankCode + ", proxyLookupId=" + proxyLookupId + "]";
        }
    }

    /** Empty when the payment does not exist or belongs to someone else. */
    Optional<StoredCreditor> findCreditor(String tenantId, String customerId, String paymentId);

    /** An account at another bank, as the customer typed it. Set for SG_FAST_ACCOUNT only; toAccountId is then null. A PayNow proxy or QR payment has neither: it carries proxyLookupId. */
    record Creditor(String accountNumber, String bankCode, String name, Overseas overseas) {
        public Creditor(String accountNumber, String bankCode, String name) {
            this(accountNumber, bankCode, name, null);
        }

        /** The beneficiary abroad is personal data: never printed. */
        @Override
        public String toString() {
            return "Creditor[" + (overseas == null ? "kind=ACCOUNT, bankCode=" + bankCode : "kind=OVERSEAS, country=" + overseas.country()) + "]";
        }
    }

    /**
     * A beneficiary abroad (M6), passed to payment-process as typed: the beneficiary and the bank are opaque maps the BFF neither reads nor
     * reorders. The corridor, purposes, quote and screening are decided downstream.
     */
    record Overseas(String country, java.util.Map<String, Object> beneficiary, java.util.Map<String, Object> bank, String quoteId,
                    Money creditAmount, String chargeBearer, String purposeCode, String proxyLookupId) {
        @Override
        public String toString() {
            return "Overseas[country=" + country + ", quoteId=" + quoteId + "]";
        }
    }

    /** How a payment repeats (#312): the frequency, every n-th period, and when it ends (a count, an end date, or neither). */
    record Recurrence(String frequency, Integer interval, Integer count, java.time.LocalDate endDate, String businessDayRule) {
    }

    record Start(String type, String fromAccountId, String toAccountId, Creditor creditor, Money amount, String reference, String payeeId,
                 String proxyLookupId, String qrPayload, String billerCode, String billReference, java.time.LocalDate requestedExecutionDate,
                 Recurrence recurrence) {
        public Start(String type, String fromAccountId, String toAccountId, Creditor creditor, Money amount, String reference, String payeeId,
                     String proxyLookupId, String qrPayload, String billerCode, String billReference) {
            this(type, fromAccountId, toAccountId, creditor, amount, reference, payeeId, proxyLookupId, qrPayload, billerCode, billReference,
                    null, null);
        }

        public Start(String type, String fromAccountId, String toAccountId, Creditor creditor, Money amount, String reference, String payeeId) {
            this(type, fromAccountId, toAccountId, creditor, amount, reference, payeeId, null, null, null, null, null, null);
        }

        public Start(String type, String fromAccountId, String toAccountId, Creditor creditor, Money amount, String reference, String payeeId,
                     String proxyLookupId, String qrPayload) {
            this(type, fromAccountId, toAccountId, creditor, amount, reference, payeeId, proxyLookupId, qrPayload, null, null, null, null);
        }

        /** The scanned QR payload is personal data; it is never printed. */
        @Override
        public String toString() {
            return "Start[type=" + type + ", fromAccountId=" + fromAccountId + ", amount=" + amount + ", proxyLookupId=" + proxyLookupId
                    + ", qrPayload=" + (qrPayload == null ? null : "****") + ", billerCode=" + billerCode
                    + ", billReference=" + (billReference == null ? null : "****") + "]";
        }
    }

    record Started(String paymentId, PaymentStatus.State status, boolean replay) {
    }

    /** payment-process refused the call; the code is its problem code, mapped to a channel code by the adapter. */
    class Refused extends RuntimeException {
        private final int status;
        private final String code;
        private final Integer retryAfterSeconds;

        public Refused(int status, String code, String detail) {
            this(status, code, detail, null);
        }

        public Refused(int status, String code, String detail, Integer retryAfterSeconds) {
            super(detail);
            this.status = status;
            this.code = code;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public Integer retryAfterSeconds() {
            return retryAfterSeconds;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
