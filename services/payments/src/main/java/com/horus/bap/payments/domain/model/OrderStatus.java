package com.horus.bap.payments.domain.model;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Payment order lifecycle statuses and allowed state transitions. {@code CREATED} is retained temporarily until step
 * handlers (`W82`) move creation directly to {@code INITIATED}.
 */
public enum OrderStatus {
    CREATED,
    INITIATED,
    PENDING_REVIEW,
    BLOCKED,
    PENDING_AUTH,
    EXPIRED,
    RESERVED,
    SCHEDULED,
    SENT,
    UNKNOWN,
    COMPLETED,
    REJECTED,
    FAILED,
    RETURNED;

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = transitions();

    private static Map<OrderStatus, Set<OrderStatus>> transitions() {
        Map<OrderStatus, Set<OrderStatus>> m = new EnumMap<>(OrderStatus.class);
        m.put(CREATED, EnumSet.of(INITIATED, RESERVED, COMPLETED, REJECTED));
        m.put(INITIATED, EnumSet.of(REJECTED, PENDING_REVIEW, PENDING_AUTH, RESERVED, SCHEDULED));
        m.put(SCHEDULED, EnumSet.of(INITIATED, REJECTED));
        m.put(PENDING_REVIEW, EnumSet.of(INITIATED, BLOCKED));
        m.put(PENDING_AUTH, EnumSet.of(EXPIRED, RESERVED, REJECTED));
        m.put(RESERVED, EnumSet.of(SENT, COMPLETED, REJECTED));
        m.put(SENT, EnumSet.of(FAILED, UNKNOWN, COMPLETED));
        m.put(UNKNOWN, EnumSet.of(FAILED, COMPLETED));
        m.put(COMPLETED, EnumSet.of(RETURNED));
        m.put(REJECTED, EnumSet.noneOf(OrderStatus.class));
        m.put(EXPIRED, EnumSet.noneOf(OrderStatus.class));
        m.put(BLOCKED, EnumSet.noneOf(OrderStatus.class));
        m.put(FAILED, EnumSet.noneOf(OrderStatus.class));
        m.put(RETURNED, EnumSet.noneOf(OrderStatus.class));
        return m;
    }

    public boolean canTransitionTo(OrderStatus next) {
        return next != null && ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()).contains(next);
    }

    public Set<OrderStatus> allowedNext() {
        return Set.copyOf(ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()));
    }

    public boolean isTerminal() {
        return ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()).isEmpty();
    }
}
