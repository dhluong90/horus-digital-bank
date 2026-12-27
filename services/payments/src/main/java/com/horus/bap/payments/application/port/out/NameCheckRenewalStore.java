package com.horus.bap.payments.application.port.out;

import java.time.Instant;
import java.util.Optional;

/** The renewals of name checks (#701), and whether the bank's own records show a payment as released. No name is ever kept here. */
public interface NameCheckRenewalStore {

    /**
     * One renewal or refusal, kept for good. {@code reason} is null for a renewal; the new values are null when the hub gave none.
     */
    record Renewal(String tenantId, String paymentId, String lookupId, String submitKey, String reason, String oldReference,
                   String newReference, Instant oldEnd, Instant newEnd, Instant at) {
    }

    /** True when the payment of this party was released after a call-back, or let go by two people. */
    boolean released(String tenantId, String paymentId, String partyId);

    /** The payment that is paid by this lookup, when there is one. */
    Optional<String> paymentOf(String tenantId, String lookupId);

    /** The one renewal of the payment that succeeded. */
    Optional<Renewal> renewed(String tenantId, String paymentId);

    void save(Renewal renewal);
}
