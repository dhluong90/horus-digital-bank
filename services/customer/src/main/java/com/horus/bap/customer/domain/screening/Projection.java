package com.horus.bap.customer.domain.screening;

import java.util.Collection;

/**
 * The effective restriction of a party: the union of its active holds. {@code restricted} is true if any RESTRICT or INTERIM hold
 * is active; {@code status} is SUSPENDED if any SUSPEND hold is active, else the lifecycle status the party had before any hold.
 */
public record Projection(boolean restricted, String status) {

    public static final String SUSPENDED = "SUSPENDED";

    public static Projection of(String lifecycleStatus, Collection<Hold> activeHolds) {
        boolean restricted = activeHolds.stream().anyMatch(h -> h.kind() == HoldKind.RESTRICT || h.kind() == HoldKind.INTERIM);
        boolean suspended = activeHolds.stream().anyMatch(h -> h.kind() == HoldKind.SUSPEND);
        return new Projection(restricted, suspended ? SUSPENDED : lifecycleStatus);
    }
}
