package com.horus.bap.payments.domain.model.v2;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The Payment Order v2 lifecycle of ADR-0008 and ADR-0009. Main path INITIATED, VALIDATED, AUTHORISED, ROUTED, SENT, then
 * SETTLED, FAILED or RETURNED; the hub states (ROUTED onwards) come only from the hub. ROUTED with {@code hubPending} is
 * the hub's PDNG, not a state of its own.
 */
public enum OrderStateV2 {
    SCHEDULED,
    INITIATED,
    VALIDATED,
    PENDING_REVIEW,
    BLOCKED,
    PENDING_AUTH,
    EXPIRED,
    AUTHORISED,
    REJECTED,
    ROUTED,
    SENT,
    SETTLED,
    FAILED,
    UNKNOWN,
    RETURNED;

    private static final Map<OrderStateV2, Set<OrderStateV2>> NEXT = table();

    private static Map<OrderStateV2, Set<OrderStateV2>> table() {
        Map<OrderStateV2, Set<OrderStateV2>> m = new EnumMap<>(OrderStateV2.class);
        // The customer confirms a payment for a later date when it is made; it then goes on waiting for its day (D-122).
        m.put(SCHEDULED, EnumSet.of(INITIATED, PENDING_AUTH, REJECTED));
        m.put(INITIATED, EnumSet.of(VALIDATED, REJECTED));
        m.put(VALIDATED, EnumSet.of(PENDING_REVIEW, BLOCKED, PENDING_AUTH, AUTHORISED, REJECTED));
        m.put(PENDING_REVIEW, EnumSet.of(VALIDATED, BLOCKED));
        m.put(PENDING_AUTH, EnumSet.of(VALIDATED, SCHEDULED, EXPIRED));
        // A hub status may skip ACCP (ACSP or ACSC first); the ranking applies the highest one seen.
        m.put(AUTHORISED, EnumSet.of(ROUTED, SENT, SETTLED, FAILED, UNKNOWN));
        m.put(ROUTED, EnumSet.of(SENT, SETTLED, FAILED, UNKNOWN));
        m.put(SENT, EnumSet.of(SETTLED, FAILED, UNKNOWN));
        m.put(UNKNOWN, EnumSet.of(ROUTED, SENT, SETTLED, FAILED));
        m.put(SETTLED, EnumSet.of(RETURNED));
        for (OrderStateV2 s : EnumSet.of(BLOCKED, EXPIRED, REJECTED, FAILED, RETURNED)) {
            m.put(s, EnumSet.noneOf(OrderStateV2.class));
        }
        return m;
    }

    public boolean canMoveTo(OrderStateV2 next) {
        return next != null && NEXT.get(this).contains(next);
    }

    /** No further transition, except a return after SETTLED. */
    public boolean isFinal() {
        return this == SETTLED || NEXT.get(this).isEmpty();
    }

    /** The order is with the hub, or was handed to it: hub statuses apply. */
    public boolean acceptsHubStatus() {
        return this == AUTHORISED || this == ROUTED || this == SENT || this == UNKNOWN || this == SETTLED;
    }

    /** The v2 reading of a v1 order status (ADR-0008 mapping: RESERVED is AUTHORISED, COMPLETED is SETTLED). */
    public static OrderStateV2 fromStored(String stored) {
        return switch (stored) {
            case "CREATED" -> INITIATED;
            case "RESERVED" -> AUTHORISED;
            case "COMPLETED" -> SETTLED;
            default -> valueOf(stored);
        };
    }
}
