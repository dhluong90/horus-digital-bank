package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

/** Something the customer is told, such as money received (#321) or a repeating payment that was not made. Plain words, no state names. */
public record PaymentAlert(String tenantId, String alertId, String partyId, Kind kind, String sourceKey, String paymentId, String accountId,
                           Money amount, String counterparty, String reasonCode, String entryReference, String title, String body, Instant createdAt,
                           Instant readAt) {

    /** {@code entryReference} is the reference of the account entry the alert is about, so the app opens that entry from the alert. */
    public enum Kind {
        CREDIT_RECEIVED, PAYMENT_RETURNED, RECALL_REQUESTED, REPAIR_RESOLVED, MANDATE_DEBIT, MANDATE_ENDED,
        /** A payment of a repeating plan was never made: there is no payment to open. */
        PLAN_PAYMENT_MISSED,
        /** A payment of a repeating plan was made on its day and did not go through. */
        PLAN_PAYMENT_FAILED,
        LIMIT_RAISED, MONEY_LOCK_RELEASED,
        /** Asked for and still waiting, so the customer can cancel it. */
        LIMIT_RAISE_REQUESTED, MONEY_LOCK_UNLOCK_REQUESTED,
        /** Our operator or the receiving bank turned down the request for a payment back. */
        RECALL_REFUSED,
        /** An organisation asks for a new direct debit. */
        MANDATE_REQUESTED,
        /** The customer, or somebody with their session, stopped a plan, skipped one payment of it or cancelled a scheduled payment (D-122). */
        PLAN_STOPPED, PLAN_PAYMENT_SKIPPED, SCHEDULED_PAYMENT_CANCELLED,
        /** Nobody confirmed the first payment of a plan, so the plan ended with it (#774). */
        PLAN_NOT_SET_UP;

        private static final Set<Kind> TOPICS = EnumSet.range(PLAN_PAYMENT_MISSED, PLAN_NOT_SET_UP);

        /** The {@code kind} of the contracts, whose values are closed: a newer meaning goes out as the nearest one, with a {@link #topic()}. */
        public String contractKind() {
            return TOPICS.contains(this) ? PAYMENT_RETURNED.name() : name();
        }

        /** The optional {@code topic} of the contracts (D-144); null when {@link #contractKind()} says it all. */
        public String topic() {
            return TOPICS.contains(this) ? name() : null;
        }
    }
}
