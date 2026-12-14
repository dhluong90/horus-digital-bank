package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Asks {@code payments} whether an order repeats an earlier payment of the same customer from the same account (#303). Tenant, customer
 * and account scope are decided there from the stored order; this service sends only the order id and the window.
 */
public interface DuplicateLookup {

    /** The earlier payment as the customer may see it: the payee name already masked (D-099), the amount and the time. */
    record Earlier(String paymentId, String paymentType, Money amount, String payeeNameMasked, Instant createdAt) {
    }

    /** {@code 503} or a timeout is {@link DownstreamUnavailableException}: nothing was decided, the step may be repeated. */
    Optional<Earlier> find(String tenantId, String paymentId, Duration window);
}
