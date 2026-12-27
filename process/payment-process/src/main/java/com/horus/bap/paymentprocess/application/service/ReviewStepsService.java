package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.PaymentStops;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Follows an order held for a check until it is let go, refused, or nobody decided in time (#674). */
public class ReviewStepsService implements ReviewSteps {

    /** The internal reason payments keeps when no person decided. The customer reads the general refusal. */
    static final String NO_DECISION = "NOT_DECIDED_IN_TIME";
    private static final String LOOKUP_EXPIRED = "PROXY_LOOKUP_EXPIRED";
    private static final Logger LOG = LoggerFactory.getLogger(ReviewStepsService.class);

    private final OrdersV2Gateway orders;
    private final PaymentStops stops;
    private final PaymentsGateway payments;
    private final Clock clock;

    public ReviewStepsService(OrdersV2Gateway orders, PaymentStops stops, PaymentsGateway payments, Clock clock) {
        this.orders = Objects.requireNonNull(orders);
        this.stops = Objects.requireNonNull(stops);
        this.payments = Objects.requireNonNull(payments);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Next look(String tenantId, String paymentId) {
        OrdersV2Gateway.Order order;
        try {
            order = orders.get(tenantId, paymentId);
        } catch (DownstreamUnavailableException e) {
            // An outage longer than the engine's retries must not leave the payment open: it is only asked again later.
            LOG.warn("held order {} could not be read, asking again on the next beat", paymentId);
            return Next.WAIT;
        }
        return switch (order.status()) {
            case "PENDING_REVIEW" -> stillHeld(order) ? Next.WAIT : Next.EXPIRE;
            case "VALIDATED" -> Next.RELEASED;
            case "BLOCKED" -> Next.REFUSED;
            default -> Next.REPAIR;
        };
    }

    /** Payments fixes the end of the hold; the process keeps no figure of its own (D-146). */
    private boolean stillHeld(OrdersV2Gateway.Order order) {
        if (order.holdEndsAt() == null) {
            LOG.warn("held order {} came without the end of its hold, so only a decision ends it", order.paymentId());
            return true;
        }
        return clock.instant().isBefore(order.holdEndsAt());
    }

    @Override
    public Next expire(String tenantId, String key, String paymentId) {
        try {
            return orders.endUndecided(tenantId, key, paymentId, NO_DECISION) instanceof Done ? Next.REFUSED : Next.WAIT;
        } catch (DownstreamUnavailableException e) {
            LOG.warn("held order {} could not be ended, trying again on the next beat", paymentId);
            return Next.WAIT;
        }
    }

    @Override
    public Optional<String> stop(String tenantId, String partyId, String paymentType, String proxyLookupId) {
        Optional<String> stop = stops.find(tenantId, partyId, paymentType);
        if (stop.isPresent() || proxyLookupId == null) {
            return stop;
        }
        // Payments refuses to submit on a name check that lapsed, so the customer is told now instead of after the confirmation.
        boolean valid = payments.proxyRegisteredName(tenantId, proxyLookupId)
                .filter(l -> l.expiresAt() != null && clock.instant().isBefore(l.expiresAt())).isPresent();
        return valid ? Optional.empty() : Optional.of(LOOKUP_EXPIRED);
    }
}
