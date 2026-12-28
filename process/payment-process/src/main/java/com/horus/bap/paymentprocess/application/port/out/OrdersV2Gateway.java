package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import java.time.Instant;
import java.util.Optional;

/**
 * Payment Order v2 in {@code payments} ({@code /api/v2/payment-orders}, ADR-0008) and its daily limit reservations. Every
 * write carries the step's idempotency key. A refusal comes back as data; an unreachable service as
 * {@link DownstreamUnavailableException}.
 */
public interface OrdersV2Gateway {

    /**
     * An order to create. {@code creditorBankCode} is blank for an account at this bank; for an account at another bank it
     * holds that bank's code and {@code creditorName} the name the customer typed.
     */
    record NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String debtorName,
                    String creditorAccountNumber, String creditorBankCode, String creditorName, Money amount, String remittance,
                    String endToEndId, String uetr, String payeeId, String proxyLookupId, String qrPayload, String billerCode, String billReference,
                    com.horus.bap.paymentprocess.domain.model.ScheduleSpec schedule, String route,
                    com.horus.bap.paymentprocess.domain.model.OverseasCreditor overseas) {

        /** An order for a creditor that is not overseas. */
        public NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String debtorName,
                        String creditorAccountNumber, String creditorBankCode, String creditorName, Money amount, String remittance,
                        String endToEndId, String uetr, String payeeId, String proxyLookupId, String qrPayload, String billerCode, String billReference,
                        com.horus.bap.paymentprocess.domain.model.ScheduleSpec schedule) {
            this(paymentId, paymentType, partyId, debtorAccountId, debtorName, creditorAccountNumber, creditorBankCode, creditorName,
                    amount, remittance, endToEndId, uetr, payeeId, proxyLookupId, qrPayload, billerCode, billReference, schedule, null, null);
        }

        /** An order with no schedule: made and run now. */
        public NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String debtorName,
                        String creditorAccountNumber, String creditorBankCode, String creditorName, Money amount, String remittance,
                        String endToEndId, String uetr, String payeeId, String proxyLookupId, String qrPayload, String billerCode, String billReference) {
            this(paymentId, paymentType, partyId, debtorAccountId, debtorName, creditorAccountNumber, creditorBankCode, creditorName,
                    amount, remittance, endToEndId, uetr, payeeId, proxyLookupId, qrPayload, billerCode, billReference, null);
        }

        /** An order with no biller named. */
        public NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String debtorName,
                        String creditorAccountNumber, String creditorBankCode, String creditorName, Money amount, String remittance,
                        String endToEndId, String uetr, String payeeId, String proxyLookupId, String qrPayload) {
            this(paymentId, paymentType, partyId, debtorAccountId, debtorName, creditorAccountNumber, creditorBankCode, creditorName,
                    amount, remittance, endToEndId, uetr, payeeId, proxyLookupId, qrPayload, null, null);
        }

        public NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String debtorName,
                        String creditorAccountNumber, String creditorBankCode, String creditorName, Money amount, String remittance,
                        String endToEndId, String uetr, String payeeId) {
            this(paymentId, paymentType, partyId, debtorAccountId, debtorName, creditorAccountNumber, creditorBankCode, creditorName,
                    amount, remittance, endToEndId, uetr, payeeId, null, null, null, null);
        }

        public NewOrder withDebtorName(String name) {
            return new NewOrder(paymentId, paymentType, partyId, debtorAccountId, name, creditorAccountNumber, creditorBankCode,
                    creditorName, amount, remittance, endToEndId, uetr, payeeId, proxyLookupId, qrPayload, billerCode, billReference, schedule, route, overseas);
        }

        public NewOrder withEndToEndId(String id) {
            return new NewOrder(paymentId, paymentType, partyId, debtorAccountId, debtorName, creditorAccountNumber, creditorBankCode,
                    creditorName, amount, remittance, id, uetr, payeeId, proxyLookupId, qrPayload, billerCode, billReference, schedule, route, overseas);
        }

        /** Names and account numbers appear masked only, so an order never prints them in a log. */
        @Override
        public String toString() {
            return "NewOrder[paymentId=" + paymentId + ", paymentType=" + paymentType + ", debtorAccountId=" + debtorAccountId
                    + ", creditorAccountNumber=" + (creditorAccountNumber == null ? null : ExternalCreditor.maskAccountNumber(creditorAccountNumber)) + ", creditorBankCode="
                    + creditorBankCode + ", amount=" + amount + ", uetr=" + uetr + ", proxyLookupId=" + proxyLookupId + ", qrPayload="
                    + (qrPayload == null ? null : "****") + ", billerCode=" + billerCode + ", billReference="
                    + (billReference == null ? null : "****") + ", route=" + route + ", overseas=" + overseas + "]";
        }
    }

    /**
     * What the process reads from an order. {@code submittedAt} is null until the hub was called. {@code validUntil} is the
     * order's own deadline (D-083) when payments states one, else null; the step-up wait never outlives it.
     */
    record Order(String paymentId, String status, boolean hubPending, String submissionState, Instant submittedAt,
                 String reasonCode, String reasonMessage, String isoReasonCode, Money projectedDailyTotal, Instant validUntil,
                 Instant holdEndsAt, Money amount) {

        /** {@code amount}: what the order pays now; the customer may have changed it while the order waited for its day (#740). */
        public Order(String paymentId, String status, boolean hubPending, String submissionState, Instant submittedAt,
                     String reasonCode, String reasonMessage, String isoReasonCode, Money projectedDailyTotal, Instant validUntil,
                     Instant holdEndsAt) {
            this(paymentId, status, hubPending, submissionState, submittedAt, reasonCode, reasonMessage, isoReasonCode,
                    projectedDailyTotal, validUntil, holdEndsAt, null);
        }

        /** {@code holdEndsAt}: when payments ends the hold for a check of a held order (#674); null otherwise or when payments does not say. */
        public Order(String paymentId, String status, boolean hubPending, String submissionState, Instant submittedAt,
                     String reasonCode, String reasonMessage, String isoReasonCode, Money projectedDailyTotal, Instant validUntil) {
            this(paymentId, status, hubPending, submissionState, submittedAt, reasonCode, reasonMessage, isoReasonCode,
                    projectedDailyTotal, validUntil, null);
        }

        public Order(String paymentId, String status, boolean hubPending, String submissionState, Instant submittedAt,
                     String reasonCode, String reasonMessage, String isoReasonCode, Money projectedDailyTotal) {
            this(paymentId, status, hubPending, submissionState, submittedAt, reasonCode, reasonMessage, isoReasonCode,
                    projectedDailyTotal, null);
        }

        public boolean settled() {
            return "SETTLED".equals(status);
        }

        public boolean failed() {
            return "FAILED".equals(status) || "REJECTED".equals(status) || "RETURNED".equals(status) || "EXPIRED".equals(status)
                    || "BLOCKED".equals(status);
        }

        public boolean unknown() {
            return "UNKNOWN".equals(status);
        }
    }

    /** A transition {@code payments} refused: the code of its problem answer. */
    record Refusal(String code, String message) {
    }

    sealed interface Outcome permits Done, Refused {
    }

    record Done(Order order) implements Outcome {
    }

    record Refused(Refusal refusal) implements Outcome {
    }

    sealed interface Reservation permits Reserved, Exceeded {
    }

    record Reserved(String reservationId) implements Reservation {
    }

    /** {@code reasonCode} is PER_PAYMENT_LIMIT_EXCEEDED when a cap for one payment refused, LIMIT_EXCEEDED when the day did. */
    record Exceeded(String reasonCode, String reasonMessage) implements Reservation {
    }

    Order create(String tenantId, String key, NewOrder order);

    Order get(String tenantId, String paymentId);

    Order validate(String tenantId, String key, String paymentId);

    Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /** {@link #reject} for an order the customer may have cancelled meanwhile: payments' refusal is an answer, not a failure (#740). */
    Outcome rejectIfOpen(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /** VALIDATED to PENDING_REVIEW: the order is held for a check (#305). {@code waitsForDecision}: see {@code OrderV2Steps}. */
    Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision);

    /** VALIDATED to BLOCKED: the screening answered a true hit (#305). The customer is only ever told the generic text. */
    Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId);

    /**
     * PENDING_REVIEW to BLOCKED because nobody decided by {@link Order#holdEndsAt} (#674). Sent with {@code onlyIfHeld}, so payments
     * refuses it with 409 when the order is no longer held or its end has not been reached by payments' clock; that comes back as
     * {@link Refused} and the order is read again.
     */
    Outcome endUndecided(String tenantId, String key, String paymentId, String reasonCode);

    /** VALIDATED to PENDING_AUTH ({@code requestPaymentOrderAuthorisationV2}); a state the order is not in comes back as {@link Refused}. */
    default Outcome requestAuthorisation(String tenantId, String key, String paymentId) {
        return requestAuthorisation(tenantId, key, paymentId, null);
    }

    /** The same, and the order keeps {@code limitReservationId} (or none, when null) until it ends (#716). */
    Outcome requestAuthorisation(String tenantId, String key, String paymentId, String limitReservationId);

    /**
     * Signs the order with the customer's one-time step-up token ({@code signPaymentOrderV2}). {@code 422 STEP_UP_INVALID} and
     * {@code 409} come back as {@link Refused}; {@code 503 STEP_UP_UNAVAILABLE} is {@link DownstreamUnavailableException}
     * (nothing was signed, the same key may be repeated). This service never calls iam: payments spends the token.
     */
    Outcome sign(String tenantId, String key, String paymentId, String stepUpToken);

    /** PENDING_AUTH to EXPIRED when the step-up window passed; a state the order is not in comes back as {@link Refused}. */
    Outcome expire(String tenantId, String key, String paymentId);

    /** {@code 422 INSUFFICIENT_FUNDS} (pattern B) and {@code 409} come back as {@link Refused}. */
    Outcome authorise(String tenantId, String key, String paymentId, String limitReservationId);

    /** The single submission (D-082). {@code 503 HUB_UNAVAILABLE} is {@link DownstreamUnavailableException}: nothing was sent. */
    Order submitToHub(String tenantId, String key, String paymentId);

    Order queryHubStatus(String tenantId, String key, String paymentId);

    /** {@code 409} (for example the hub reports the order pending) comes back as {@link Refused}. */
    Outcome markStatusUnknown(String tenantId, String key, String paymentId);

    Reservation reserveLimit(String tenantId, String key, String partyId, String limitType, String paymentId, Money amount,
                             Money limit, String channel);

    /**
     * The day's reserved total and the limits that apply on this channel, read after a refusal.
     *
     * @return empty when payments cannot say; the refusal then carries no figure
     */
    Optional<LimitPosition> limitPosition(String tenantId, String partyId, String limitType, String currency, String channel);

    /**
     * What payments says just before a payment that waited is sent (#716).
     *
     * @param reasonCode   the limit that no longer allows it; null while it fits
     * @param countedToday what was counted on the day of its reservation, up to and including this payment
     * @param validUntil   when the accepted rate ends; null without one
     */
    record SendCheck(boolean fitsLimits, String reasonCode, Money countedToday, Instant validUntil) {
    }

    /**
     * Whether the payment still fits the limits of payments: the bank's caps on this channel and the customer's own limit, as they are now.
     * Unlike {@link #limitPosition} it never leaves the answer open.
     *
     * @return empty when the payment no longer holds its part of the limit: it cannot be sent, and asking again gives the same answer
     * @throws DownstreamUnavailableException when payments cannot tell; the step is then tried again
     */
    Optional<SendCheck> checkBeforeSending(String tenantId, String paymentId, String limitReservationId, String channel);

    /** Releases the reservation of the payment, if any; releasing twice changes nothing. */
    void releaseLimit(String tenantId, String key, String reservationKey);
}
