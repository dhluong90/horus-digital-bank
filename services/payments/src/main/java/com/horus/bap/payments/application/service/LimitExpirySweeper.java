package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.LimitReservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives the daily limit back for every reservation that is past its expiry and was never handed to the hub (#160): an order
 * that stopped before it completed must not keep using the customer's limit until the next reservation happens to clean it up.
 * Pinned reservations (payment in flight) are never touched; the order's outcome ends those. Each reservation is expired in its
 * own transaction and its own tenant, so one failure leaves the others done.
 */
public class LimitExpirySweeper {

    private static final Logger LOG = LoggerFactory.getLogger(LimitExpirySweeper.class);

    private final LimitStore store;
    private final LimitService limits;
    private final Transactions tx;

    public LimitExpirySweeper(LimitStore store, LimitService limits, Transactions tx) {
        this.store = store;
        this.limits = limits;
        this.tx = tx;
    }

    /** @return the number of reservations this run expired */
    public int sweep(int batch) {
        int done = 0;
        for (LimitReservation due : store.findDueForSweep(batch)) {
            try {
                boolean expired = tx.inTransaction(() ->
                    limits.expireDue(due.tenantId(), due.reservationId(), "limit-expiry-sweep"));
                if (expired) {
                    done++;
                }
            } catch (RuntimeException e) {
                LOG.warn("limit reservation {} of tenant {} not expired yet: {}", due.reservationId(), due.tenantId(), e.getMessage());
            }
        }
        return done;
    }
}
