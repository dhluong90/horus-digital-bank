package com.horus.bap.payments.application.port.out;

import java.time.Instant;

/**
 * Counts the proxy lookups of one party (#364). A replacement for another store (for example Redis) is a bean of this type.
 */
public interface ProxyLookupBudget {

    /**
     * Records one lookup attempt of {@code partyId} in the window starting at {@code windowStart}, atomically across replicas,
     * and commits it on its own, so a lookup that then fails still counts.
     *
     * @return the number of attempts in that window, this one included
     */
    int recordAttempt(String tenantId, String partyId, Instant windowStart);
}
