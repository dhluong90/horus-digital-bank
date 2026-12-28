package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.SendCheck;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentStops;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Follows an order held for a check until it is let go, refused, or nobody decided in time (#674). */
public class ReviewStepsService implements ReviewSteps {

    /** The internal reason payments keeps when no person decided. The customer reads the general refusal. */
    static final String NO_DECISION = "NOT_DECIDED_IN_TIME";
    private static final String LIMIT_EXCEEDED = "LIMIT_EXCEEDED";
    private static final String RATE_EXPIRED = "FX_QUOTE_EXPIRED";
    private static final String STATE_CONFLICT = "PAYMENT_STATE_CONFLICT";
    private static final Logger LOG = LoggerFactory.getLogger(ReviewStepsService.class);

    private final OrdersV2Gateway orders;
    private final PaymentStops stops;
    private final NameCheckValidity nameCheck;
    private final Clock clock;
    private final Duration sendMargin;

    public ReviewStepsService(OrdersV2Gateway orders, PaymentStops stops, NameCheckValidity nameCheck, Clock clock, Duration sendMargin) {
        this.sendMargin = Objects.requireNonNull(sendMargin);
        this.orders = Objects.requireNonNull(orders);
        this.stops = Objects.requireNonNull(stops);
        this.nameCheck = Objects.requireNonNull(nameCheck);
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
        return stop(tenantId, partyId, paymentType, proxyLookupId, clock.instant());
    }

    @Override
    public LastCheck lastCheck(String tenantId, Outgoing p) {
        Instant at = p.asking() ? clock.instant().plus(sendMargin) : clock.instant();
        Optional<String> stop = stop(tenantId, p.partyId(), p.paymentType(), p.proxyLookupId(), at);
        if (stop.isPresent()) {
            return new LastCheck(stop.get(), null);
        }
        Optional<SendCheck> answer = orders.checkBeforeSending(tenantId, p.paymentId(), p.limitReservationId(), p.limitChannel());
        if (answer.isEmpty()) {
            return new LastCheck(STATE_CONFLICT, null, true);
        }
        SendCheck check = answer.get();
        if (check.validUntil() != null && !at.isBefore(check.validUntil())) {
            return new LastCheck(RATE_EXPIRED, check.countedToday());
        }
        if (!check.fitsLimits()) {
            return new LastCheck(check.reasonCode() == null ? LIMIT_EXCEEDED : check.reasonCode(), check.countedToday());
        }
        return new LastCheck(null, check.countedToday());
    }

    private Optional<String> stop(String tenantId, String partyId, String paymentType, String proxyLookupId, Instant at) {
        Optional<String> stop = stops.find(tenantId, partyId, paymentType);
        // Payments refuses to submit on a name check that lapsed, so the customer is told now instead of after the confirmation.
        return stop.isPresent() || nameCheck.allows(tenantId, proxyLookupId, at) ? stop : Optional.of(NameCheckValidity.ENDED);
    }
}
