package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ScreeningExemptionUseCase;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.ScreeningExemptionEvents;
import com.horus.bap.payments.application.port.out.ScreeningExemptionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * D-110 condition 8. payment-process decides the exemption from its lookups; payments owns the order, so it checks the claim against
 * the order (same customer, same two accounts, a payment type that credits only {@code creditorAccountId}), then writes the append-only
 * audit row and the outbox event in one transaction. The rule id and the product list come from payments' own configuration, never from the caller. The row is keyed by the payment, so a retry writes nothing twice.
 */
public class ScreeningExemptionService implements ScreeningExemptionUseCase {

    private final OrderV2Store orders;
    private final ScreeningExemptionStore store;
    private final ScreeningExemptionEvents events;
    private final Transactions tx;
    private final Clock clock;
    private final Set<String> paymentTypes;
    private final String ruleId;
    private final List<String> ownAccountProducts;

    public ScreeningExemptionService(OrderV2Store orders, ScreeningExemptionStore store, ScreeningExemptionEvents events, Transactions tx,
                                     Clock clock, Set<String> paymentTypes, String ruleId, Set<String> ownAccountProducts) {
        this.orders = orders;
        this.store = store;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.paymentTypes = Set.copyOf(paymentTypes);
        this.ruleId = ruleId;
        this.ownAccountProducts = List.copyOf(new TreeSet<>(ownAccountProducts));
    }

    @Override
    public ScreeningExemption record(Record c) {
        return tx.inTransaction(() -> {
            var existing = store.find(c.tenantId(), c.paymentId());
            if (existing.isPresent()) {
                return existing.get();
            }
            PaymentOrderV2 o = orders.find(c.tenantId(), c.paymentId()).orElseThrow(() -> new OrderNotFound(c.paymentId()));
            boolean creditsOnlyThatAccount = "ACCOUNT".equals(o.creditor().get("kind"))
                    && c.creditorAccountId().equals(String.valueOf(o.creditor().get("accountNumber")));
            if (!paymentTypes.contains(o.paymentType()) || !c.customerId().equals(o.partyId())
                    || !c.debtorAccountId().equals(o.debtorAccountId()) || !creditsOnlyThatAccount) {
                throw ProblemException.unprocessable("SCREENING_EXEMPTION_NOT_APPLICABLE", "Screening exemption refused",
                        "The order is not the customer's own move between the two named accounts.");
            }
            ScreeningExemption e = new ScreeningExemption(c.tenantId(), c.paymentId(), c.customerId(), c.debtorAccountId(),
                    c.creditorAccountId(), o.paymentType(), ScreeningExemption.EXEMPT_OWN_ACCOUNT, ruleId, ownAccountProducts,
                    c.actor(), c.correlationId(), clock.instant());
            if (!store.insert(e)) {
                return store.find(c.tenantId(), c.paymentId()).orElseThrow();
            }
            events.exempted(e);
            return e;
        });
    }
}
