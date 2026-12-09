package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Releases channel holds through core-acl after the order fails, or after the hub accepts an order whose hold it cannot
 * consume (capability 6a, #277). Runs only for a tenant on pattern B (D-080); the call to the core is outside any
 * transaction and is repeated until it succeeds.
 */
public class HoldReleaseJob {

    private final OrderV2UseCase orders;
    private final int batch;

    public HoldReleaseJob(OrderV2UseCase orders, int batch) {
        this.orders = orders;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${payments.v2.holds.release-interval:5s}")
    public void run() {
        orders.releaseHolds(batch);
    }
}
