package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.DuplicateCheckUseCase;
import com.horus.bap.payments.application.port.out.DuplicateOrderLookup;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public class DuplicateCheckService implements DuplicateCheckUseCase {

    /**
     * Orders that count as "a payment the customer made": just created or validated, or held for a review (so two identical payments sent at once cannot both pass: orders are ordered by creation time and
     * payment id, each sees only the ones before it, so exactly the later one is held), authorised or on their way. An order that waits for the customer, or ended without money moving, is not a payment
     * the customer could be repeating.
     */
    static final List<String> COUNTED = Stream.of(OrderStateV2.INITIATED, OrderStateV2.VALIDATED, OrderStateV2.PENDING_REVIEW, OrderStateV2.AUTHORISED, OrderStateV2.ROUTED, OrderStateV2.SENT, OrderStateV2.SETTLED,
            OrderStateV2.UNKNOWN).map(Enum::name).toList();

    private final OrderV2Store orders;
    private final DuplicateOrderLookup lookup;
    private final Clock clock;
    private final MaskedPayees payees;
    private final Duration window;

    public DuplicateCheckService(OrderV2Store orders, DuplicateOrderLookup lookup, Clock clock, Duration window, MaskedPayees payees) {
        this.payees = payees;
        this.window = window;
        this.orders = orders;
        this.lookup = lookup;
        this.clock = clock;
    }

    @Override
    public Optional<Earlier> find(String tenantId, String paymentId) {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("window must be positive");
        }
        orders.find(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        return lookup.newestRepeat(tenantId, paymentId, clock.instant().minus(window), COUNTED)
                .map(r -> new Earlier(r.paymentId(), r.paymentType(), r.amount(), payees.of(tenantId, r.paymentId()), r.createdAt()));
    }
}
