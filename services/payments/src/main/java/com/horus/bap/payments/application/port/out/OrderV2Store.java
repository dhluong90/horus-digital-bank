package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Payment Orders v2. Every query carries the tenant. */
public interface OrderV2Store {

    void insert(PaymentOrderV2 order, String debtorName);

    Optional<PaymentOrderV2> find(String tenantId, String paymentId);

    /** Locks the row so two transitions of one order run one after the other. */
    Optional<PaymentOrderV2> findForUpdate(String tenantId, String paymentId);

    void update(PaymentOrderV2 order);

    /** The debtor name from KYC that the Process layer gave at creation, for the hub instruction. */
    Optional<String> debtorName(String tenantId, String paymentId);

    /** Newest first, after the cursor (an order's createdAt and paymentId), at most {@code limit} plus one. */
    List<PaymentOrderV2> page(String tenantId, String partyId, List<OrderStateV2> states, String afterCursor, int limit);

    /** Sum of the party's orders of the type and day that still count toward the daily limit. */
    Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency);

    /** Orders of every tenant whose channel hold must be released, oldest first. */
    List<PaymentOrderV2> holdsToRelease(int limit);

    /** Records a hub event id; false when it was seen before (the inbox). */
    boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId);
}
