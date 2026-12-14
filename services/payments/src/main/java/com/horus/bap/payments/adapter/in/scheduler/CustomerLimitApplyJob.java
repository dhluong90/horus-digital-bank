package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.CustomerLimitUseCase;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Makes every raised customer limit whose wait has elapsed the limit in force, with its audit row and event (D-104). A payment already
 * counts a due raise on the database clock, so a late run only delays the record and the alert, never the limit.
 */
public class CustomerLimitApplyJob {

    private final CustomerLimitUseCase limits;
    private final int batch;

    public CustomerLimitApplyJob(CustomerLimitUseCase limits, int batch) {
        this.limits = limits;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.customer-limits.initial-delay:PT30S}",
            fixedDelayString = "${payments.customer-limits.apply-interval:60s}")
    public void run() {
        limits.applyDue(batch);
    }
}
