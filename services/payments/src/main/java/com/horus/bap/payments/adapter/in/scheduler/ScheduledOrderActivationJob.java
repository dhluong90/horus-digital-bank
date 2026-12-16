package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import org.springframework.scheduling.annotation.Scheduled;

/** Starts the scheduled orders whose day has come (#311); the Process layer then runs every check again. */
public class ScheduledOrderActivationJob {

    private final OrderV2UseCase orders;
    private final int batch;

    public ScheduledOrderActivationJob(OrderV2UseCase orders, int batch) {
        this.orders = orders;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.scheduling.activation.initial-delay:PT30S}",
            fixedDelayString = "${payments.scheduling.activation.interval:PT30S}")
    public void run() {
        orders.activateDue(batch);
    }
}
