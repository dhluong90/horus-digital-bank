package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Payment Orders v2. Every query carries the tenant. */
public interface OrderV2Store {

    void insert(PaymentOrderV2 order, String debtorName);

    Optional<PaymentOrderV2> find(String tenantId, String paymentId);

    /** The tenant's orders with these ids, in one query and in no order; an unknown id is left out. */
    List<PaymentOrderV2> findAll(String tenantId, List<String> paymentIds);

    /**
     * The payee name a payment keeps.
     *
     * @param name       for a biller the name the bank's biller list gave when the payment was made; for any other kind the checked, typed or
     *                   looked-up name, which may be a person's full name. Null when there is only {@code qrMerchant}
     * @param biller     true when the payee is a biller of the bank's list
     * @param qrMerchant the merchant name of a scanned QR, which is what the customer confirmed; null for every other payment
     */
    record PayeeName(String name, boolean biller, String qrMerchant) {
    }

    /** The payee name of each payment by payment id, in one query; a payment without any name is left out. Read it through {@code MaskedPayees}. */
    Map<String, PayeeName> payeeNames(String tenantId, List<String> paymentIds);

    /** True when an order of the tenant already routes by this proxy lookup (#292: one lookup backs one order). */
    boolean proxyLookupUsed(String tenantId, String proxyLookupId);

    /** Locks the row so two transitions of one order run one after the other. */
    Optional<PaymentOrderV2> findForUpdate(String tenantId, String paymentId);

    void update(PaymentOrderV2 order);

    /** Writes a new amount, and the approval that goes with it, of an order that has not started. */
    void updateAmount(PaymentOrderV2 order);

    /** The debtor name from KYC that the Process layer gave at creation, for the hub instruction. */
    Optional<String> debtorName(String tenantId, String paymentId);

    /** Newest first, after the cursor (an order's createdAt and paymentId), at most {@code limit} plus one. */
    List<PaymentOrderV2> page(String tenantId, String partyId, List<OrderStateV2> states, String afterCursor, int limit);

    /**
     * The party's SCHEDULED orders that belong to no repeating payment, soonest day first, after the cursor (the day and payment id the
     * last page ended with), at most {@code limit} plus one.
     */
    List<PaymentOrderV2> pageScheduledOneOffs(String tenantId, String partyId, String afterCursor, int limit);

    /** Sum of the party's orders of the type and day that still count toward the daily limit. */
    Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency);

    /**
     * Claims, oldest first, orders of every tenant whose channel hold must be released and that no other replica holds a
     * lease on ({@code FOR UPDATE SKIP LOCKED}); each claimed row gets a lease until {@code leaseUntil}.
     */
    List<PaymentOrderV2> claimHoldsToRelease(int limit, Instant now, Instant leaseUntil);

    /**
     * Claims, oldest date first, SCHEDULED orders of every tenant whose execution date is on or before {@code today}; an order
     * another replica holds is skipped ({@code FOR UPDATE SKIP LOCKED}). Call inside a transaction.
     */
    List<PaymentOrderV2> claimScheduledDue(LocalDate today, int limit);

    /**
     * Records that a customer step-up ({@code authorisationRef} from iam) signed this order. False when the reference was
     * already used, for this or any other order of the tenant: a reference is accepted once (#381).
     */
    /**
     * Writes the audit row for a step-up that iam spent but that did not sign the order (subject: the payment id, reason: the
     * authorisation reference and why). Runs in its own transaction, so it survives the failed sign.
     */
    void auditStepUpSpentUnsigned(String tenantId, String auditId, String paymentId, String partyId, String authorisationRef,
                                  String cause, Instant at);

    boolean firstUseOfStepUp(String tenantId, String authorisationRef, String paymentId, Instant usedAt);

    /**
     * Orders of every tenant of the service level that were sent to the hub before {@code cutoff} and are still ROUTED or SENT, oldest first.
     * Read only: the caller moves each one in its own transaction (M6, #336).
     */
    default List<PaymentOrderV2> inflightSentBefore(String serviceLevel, Instant cutoff, int limit) {
        return List.of();
    }

    /** Records a hub event id; false when it was seen before (the inbox). */
    boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId);
}
