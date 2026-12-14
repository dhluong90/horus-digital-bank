package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.service.LimitExpirySweeper;
import org.springframework.scheduling.annotation.Scheduled;

/** Expires daily-limit reservations whose time has passed and that never reached the hub (#160). */
public class LimitExpirySweepJob {

    private final LimitExpirySweeper sweeper;
    private final int batch;

    public LimitExpirySweepJob(LimitExpirySweeper sweeper, int batch) {
        this.sweeper = sweeper;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.limits.expiry-sweep.initial-delay:PT30S}",
            fixedDelayString = "${payments.limits.expiry-sweep.interval:PT30S}")
    public void run() {
        sweeper.sweep(batch);
    }
}
