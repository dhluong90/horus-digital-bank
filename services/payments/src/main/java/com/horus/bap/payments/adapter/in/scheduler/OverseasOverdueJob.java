package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import org.springframework.scheduling.annotation.Scheduled;

/** Sends overseas payments that are past their resolution deadline to repair (M6, #336). */
public class OverseasOverdueJob {

    private final OverseasTrackingUseCase tracking;
    private final int batch;

    public OverseasOverdueJob(OverseasTrackingUseCase tracking, int batch) {
        this.tracking = tracking;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${payments.overseas.sweep.interval:5m}", initialDelayString = "${payments.overseas.sweep.initial-delay:1m}")
    public void run() {
        tracking.sweepOverdue(batch);
    }
}
