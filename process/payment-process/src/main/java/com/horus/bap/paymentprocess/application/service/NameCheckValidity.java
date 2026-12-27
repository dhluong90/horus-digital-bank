package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NameCheck;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * How long the check of the receiver's name allows a payment to be sent (#716). Payments refuses to submit after its end, so a customer has no
 * longer than that to confirm, and the payment is stopped when it ended meanwhile. A released payment whose check payments renews before it
 * sends (#701) has no such end. This is the only place that decides either; a payment made
 * without a name check has no end here.
 */
public class NameCheckValidity {

    /** The refusal of a payment whose name check ended, and its words. */
    static final String ENDED = "PROXY_LOOKUP_EXPIRED";
    static final String ENDED_WORDING = "The name check timed out. Nothing was sent. Check the name again.";

    private final PaymentsGateway payments;

    public NameCheckValidity(PaymentsGateway payments) {
        this.payments = Objects.requireNonNull(payments);
    }

    /**
     * When the name check ends; empty without one, when payments renews it before it sends (#701), and also when payments does not say, which
     * {@link #allows} then refuses. A check that cannot be renewed has ended.
     */
    public Optional<Instant> end(String tenantId, String proxyLookupId) {
        return proxyLookupId == null ? Optional.empty() : payments.nameCheck(tenantId, proxyLookupId).flatMap(NameCheckValidity::end);
    }

    private static Optional<Instant> end(NameCheck check) {
        if (check.renewable() == null) {
            return Optional.ofNullable(check.expiresAt());
        }
        return check.renewable() ? Optional.empty() : Optional.of(Instant.EPOCH);
    }

    /** Whether the payment may still be sent at {@code at}; a name check payments does not know, or without an end, does not allow it. */
    public boolean allows(String tenantId, String proxyLookupId, Instant at) {
        return proxyLookupId == null || payments.nameCheck(tenantId, proxyLookupId)
                .filter(c -> Boolean.TRUE.equals(c.renewable()) || end(c).filter(at::isBefore).isPresent()).isPresent();
    }
}
