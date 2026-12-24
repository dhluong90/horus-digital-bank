package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * What the channel shows about one payment. PENDING until the process ends; PENDING_AUTH while it waits for the customer to
 * confirm with step-up; COMPLETED means money moved.
 */
public record PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                            String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                            Instant completedAt, String authKind, Instant opensAt, Hold hold, EarlierPayment duplicateOf,
                            java.time.LocalDate scheduledFor, OverseasView overseas, String channelType, String hubReference) {

    /** A status with no hub reference: every status but a settled payment whose reference payments gave (#597). */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt, Hold hold, EarlierPayment duplicateOf,
                         java.time.LocalDate scheduledFor, OverseasView overseas, String channelType) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, hold, duplicateOf, scheduledFor, overseas, channelType, null);
    }

    /** The same status with the hub's reference of the settled payment; unchanged when the reference is null. */
    public PaymentStatus withHubReference(String ref) {
        return ref == null ? this : new PaymentStatus(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode,
                reasonMessage, limit, createdAt, completedAt, authKind, opensAt, hold, duplicateOf, scheduledFor, overseas, channelType, ref);
    }

    /** A status with no configured channel type: every payment but one of a PayNow type the bank added by configuration (AT-22). */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt, Hold hold, EarlierPayment duplicateOf,
                         java.time.LocalDate scheduledFor, OverseasView overseas) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, hold, duplicateOf, scheduledFor, overseas, null);
    }

    /** A status with no beneficiary abroad: every payment but one to an overseas beneficiary (M6). */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt, Hold hold, EarlierPayment duplicateOf,
                         java.time.LocalDate scheduledFor) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, hold, duplicateOf, scheduledFor, null);
    }

    /** A status of a payment made now: no date it waits for (#311). */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt, Hold hold, EarlierPayment duplicateOf) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, hold, duplicateOf, null);
    }

    /** A status with no call-back hold (#304): every status but a PENDING payment held for the bank to call the customer. */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, null, null);
    }

    /** A status with a hold and no repeat warning (#303). */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind, Instant opensAt, Hold hold) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, opensAt, hold, null);
    }

    /**
     * The two times of a call-back hold (D-105): when the bank will call, and when the payment is cancelled if it has not reached the
     * customer. The server sets both; the app adds nothing and is never told why.
     */
    public record Hold(Instant callBackBy, Instant holdExpiresAt, CallBackContact contact) {
        public Hold(Instant callBackBy, Instant holdExpiresAt) {
            this(callBackBy, holdExpiresAt, null);
        }

        /** The same hold with who calls and on which number (screen 25). */
        public Hold withContact(CallBackContact contact) {
            return new Hold(callBackBy, holdExpiresAt, contact);
        }
    }

    /** The same status with the hold's contact set; unchanged when there is no hold. */
    public PaymentStatus withHoldContact(CallBackContact contact) {
        return hold == null ? this : new PaymentStatus(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode,
                reasonMessage, limit, createdAt, completedAt, authKind, opensAt, hold.withContact(contact), duplicateOf, scheduledFor, overseas, channelType, hubReference);
    }

    /** A status with no cooling-off end (#302): every status but a payment refused with COOLING_OFF_ACTIVE. */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt, String authKind) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, authKind, null);
    }


    /** The customer's own earlier payment that this one repeats: the payee masked as the server returns it (D-099), amount and time. Nothing else. */
    public record EarlierPayment(String payeeNameMasked, Money amount, Instant createdAt) {
    }

    public static final String STEP_UP = "STEP_UP";
    public static final String SIGNING = "SIGNING";

    /** A status that carries no confirmation request. */
    public PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                         String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                         Instant completedAt) {
        this(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit, createdAt,
                completedAt, null);
    }

    /**
     * The sheet to show while PENDING_AUTH: SIGNING when the process said so, STEP_UP for anything else it names (so a kind added
     * later never breaks the app), nothing when the payment is not waiting for the customer.
     */
    public static String authKindOf(State status, String processKind) {
        if (status != State.PENDING_AUTH || processKind == null) {
            return null;
        }
        return SIGNING.equals(processKind) ? SIGNING : STEP_UP;
    }

    /**
     * How the limits stood when a payment was declined: set only for REJECTED with LIMIT_EXCEEDED or PER_PAYMENT_LIMIT_EXCEEDED, and only
     * when the process knows what can still be sent. {@code ownLimit} is true when {@code daily} is the limit the customer set.
     */
    public record LimitDetail(Money daily, Money usedToday, Money remaining, Instant resetsAt, Money perPayment, Money sendable,
                              boolean ownLimit) {

        public LimitDetail(Money daily, Money usedToday, Money remaining, Instant resetsAt) {
            this(daily, usedToday, remaining, resetsAt, null, null, false);
        }
    }

    public enum State { PENDING, PENDING_AUTH, COMPLETED, REJECTED }

    public static final String SWIFT = "SG_SWIFT_OUT";
    public static final String XB_PAYNOW = "SG_XB_PAYNOW";

    /** True for a payment to a beneficiary abroad: its step-up is bound to the process's keyed reference, never to an account. */
    public static boolean isOverseas(String type) {
        return SWIFT.equals(type) || XB_PAYNOW.equals(type);
    }

    public boolean terminal() {
        return status != State.PENDING && status != State.PENDING_AUTH;
    }
}
