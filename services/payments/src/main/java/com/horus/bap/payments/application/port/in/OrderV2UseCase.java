package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Payment Order v2 (ADR-0008, ADR-0009). The tenant always comes from the caller's token. */
public interface OrderV2UseCase extends FirstPayments {

    record Create(String tenantId, String paymentId, String paymentType, String partyId, String payeeId, String debtorAccountId,
                  String debtorName, Money amount, Map<String, Object> creditor, String remittance, String creditorReference,
                  String uetr, String endToEndId, LocalDate requestedExecutionDate, Schedule schedule, String correlationId,
                  Biller biller) {

        public Create(String tenantId, String paymentId, String paymentType, String partyId, String payeeId, String debtorAccountId,
                      String debtorName, Money amount, Map<String, Object> creditor, String remittance, String creditorReference,
                      String uetr, String endToEndId, LocalDate requestedExecutionDate, Schedule schedule, String correlationId) {
            this(tenantId, paymentId, paymentType, partyId, payeeId, debtorAccountId, debtorName, amount, creditor, remittance,
                    creditorReference, uetr, endToEndId, requestedExecutionDate, schedule, correlationId, null);
        }

        public Create(String tenantId, String paymentId, String paymentType, String partyId, String payeeId, String debtorAccountId,
                      String debtorName, Money amount, Map<String, Object> creditor, String remittance, String creditorReference,
                      String uetr, String endToEndId, LocalDate requestedExecutionDate, String correlationId) {
            this(tenantId, paymentId, paymentType, partyId, payeeId, debtorAccountId, debtorName, amount, creditor, remittance,
                    creditorReference, uetr, endToEndId, requestedExecutionDate, null, correlationId, null);
        }

        /** The same command with the biller the directory returned (#310), found before the transaction. */
        public Create withBiller(Biller resolved) {
            return new Create(tenantId, paymentId, paymentType, partyId, payeeId, debtorAccountId, debtorName, amount, creditor,
                    remittance, creditorReference, uetr, endToEndId, requestedExecutionDate, schedule, correlationId, resolved);
        }
    }

    /**
     * Resolves what a command needs from another system, so that it is done before {@link #create} runs inside the caller's
     * transaction (a BILLER creditor's biller, #310). Returns the command unchanged when there is nothing to resolve.
     */
    default Create resolve(Create command) {
        return command;
    }

    /**
     * The order's place in a schedule. {@code recurrence} makes the order the first occurrence of a new standing instruction;
     * {@code standingInstructionId} and {@code occurrence} say the order is one occurrence of an instruction that exists.
     */
    record Schedule(Recurrence recurrence, String standingInstructionId, Integer occurrence) {
    }

    /** The order and, while it counts toward the limit, the party's projected daily total with it. */
    record View(PaymentOrderV2 order, Money projectedDailyTotal, Schedule schedule) {

        public View(PaymentOrderV2 order, Money projectedDailyTotal) {
            this(order, projectedDailyTotal, null);
        }
    }

    record Page(List<View> data, String nextCursor) {
    }

    /** A channel transition without contact to another system. Signing is not one: it spends the customer's step-up ({@link #sign}). */
    enum Step {
        ACTIVATE, VALIDATE, HOLD_FOR_REVIEW,
        /** A held order is let go by an approved decision (#676). No request leads here. */
        CLEAR_REVIEW,
        /** A held order is refused by an approved decision, before its end (#676). No request leads here. */
        REFUSE_HELD,
        /** Stops an order. One that is held for a check only once its hold has ended: before that two people decide (D-149). */
        BLOCK, REQUEST_AUTHORISATION, EXPIRE, REJECT
    }

    /**
     * {@code onlyIfHeld}: refuse unless the order is still held for a check and its hold has ended, so a step that ends a hold never
     * undoes a decision on it and never comes early (#674). {@code waitsForDecision}: the caller that holds the order waits and sends the
     * payment on when it is let go; without it the held payment can only be refused (#676).
     */
    record Transition(Step step, String reasonCode, String reasonMessage, String creditorDisplayName, boolean onlyIfHeld,
                      boolean waitsForDecision, String limitReservationId) {
        public Transition(Step step, String reasonCode, String reasonMessage, String creditorDisplayName) {
            this(step, reasonCode, reasonMessage, creditorDisplayName, false, false, null);
        }

        public static Transition hold(boolean waitsForDecision) {
            return new Transition(Step.HOLD_FOR_REVIEW, null, null, null, false, waitsForDecision, null);
        }

        public static Transition block(String reasonCode, boolean onlyIfHeld) {
            return new Transition(Step.BLOCK, reasonCode, null, null, onlyIfHeld, false, null);
        }

        /** Asks the customer to confirm; the order keeps and pins the limit reservation when one is named (#716). */
        public static Transition requestAuthorisation(String limitReservationId) {
            return new Transition(Step.REQUEST_AUTHORISATION, null, null, null, false, false, limitReservationId);
        }

        public static Transition of(Step step) {
            return new Transition(step, null, null, null);
        }
    }

    record Resolve(boolean settled, String evidenceRef, String repairItemId, String makerId, String checkerId, String reasonCode) {
    }

    /**
     * Repair gives up an order the hub never took: FAILED with {@code reasonCode}, releasing the limit reservation and any channel hold.
     * Called inside the transaction of the approved repair; it never contacts the hub (D-082).
     */
    View releaseByRepair(String tenantId, String paymentId, String reasonCode, String correlationId);

    View create(Create command);

    View get(String tenantId, String paymentId);

    /** Until when the order can still be sent at the rate the customer accepted (#716); empty for an order without a rate. */
    java.util.Optional<java.time.Instant> rateEndsAt(PaymentOrderV2 order);

    /**
     * The customer cancels an order that is still SCHEDULED (D-089). Only the customer named by {@code partyId} may; any other
     * caller, and an order that does not exist, get the same 404. An order past SCHEDULED answers 409 PAYMENT_STATE_CONFLICT.
     * Nothing was reserved or held yet, so nothing is released. Emits {@code payments.order.cancelled.v2}.
     */
    View cancel(String tenantId, String paymentId, String partyId, String correlationId);

    /**
     * Starts the SCHEDULED orders whose execution date is today or earlier in the bank's time zone: SCHEDULED to INITIATED, with
     * {@code payments.order.activated.v2}, which wakes the Process layer to run every check again. Returns how many started.
     */
    int activateDue(int batch);

    Page page(String tenantId, String partyId, List<OrderStateV2> states, String cursor, int limit);

    /**
     * The customer's payments waiting for a later day that are not part of a repeating payment, soonest day first (#311). The day of each
     * is the working day it will run on, after the calendar moved it (D-111). Another customer's orders are never in the page.
     */
    Page scheduledOneOffs(String tenantId, String partyId, String cursor, int limit);

    View transition(String tenantId, String paymentId, Transition transition, String correlationId);

    /**
     * Whether the next order of a plan needs an approval the customer never gave (D-122): the first payment was never confirmed, or the
     * amount or the payee asks for one and neither the first payment nor a raise of the amount carries it. Such an order is never made.
     */
    boolean approvalMissing(com.horus.bap.payments.domain.model.v2.StandingInstruction plan);

    /** The first payment of each plan, by plan id: the one the customer confirmed the payee with. */
    java.util.Map<String, String> firstPayments(String tenantId, java.util.List<String> instructionIds);

    /**
     * PENDING_AUTH to VALIDATED with the customer's step-up (#381, ADR-0010). Spends {@code stepUpToken} at iam with the binding
     * rebuilt from the stored order, outside any transaction, then records the signature and the single use of the returned
     * {@code authorisationRef} in one. iam unreachable: 503 STEP_UP_UNAVAILABLE and the order is unchanged; token refused or
     * reference already used: 422 STEP_UP_INVALID and the order is unchanged.
     *
     * @param key the caller's Idempotency-Key; the use at iam is keyed on it, so a retry after a lost answer gets the same reference
     */
    View sign(String tenantId, String paymentId, String stepUpToken, String key, String correlationId);

    /** VALIDATED to AUTHORISED; places the channel hold first when the tenant uses pattern B and none was given. */
    View authorise(String tenantId, String paymentId, String limitReservationId, String holdReference, String correlationId);

    /** The single submission to the hub (D-082). {@code key} is the caller's Idempotency-Key. */
    View submitToHub(String tenantId, String paymentId, String key, String correlationId);

    View queryHubStatus(String tenantId, String paymentId, String correlationId);

    View markStatusUnknown(String tenantId, String paymentId, String correlationId);

    View resolve(String tenantId, String paymentId, Resolve resolve, String correlationId);

    /**
     * Applies one {@code payment-hub.payment.*} event once (inbox on the event id). Returns false for a repeat, an unknown
     * order or a status the ranking drops.
     */
    boolean applyHubEvent(String tenantId, String eventId, String eventType, String paymentId, HubUpdate update, String correlationId);

    /** Releases the channel holds that must go (pattern B); returns how many were released. */
    int releaseHolds(int batch);
}
