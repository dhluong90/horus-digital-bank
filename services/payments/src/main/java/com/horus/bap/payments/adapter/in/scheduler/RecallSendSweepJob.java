package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.service.RecallSendSweeper;
import org.springframework.scheduling.annotation.Scheduled;

/** Retries approved recalls the hub has not taken (#319, TR-PAY-RCL-05). On whenever payments runs, so earlier approvals drain. */
public class RecallSendSweepJob {

    private final RecallSendSweeper sweeper;

    public RecallSendSweepJob(RecallSendSweeper sweeper) {
        this.sweeper = sweeper;
    }

    @Scheduled(initialDelayString = "${payments.recall.send-retry.initial-delay:PT30S}",
            fixedDelayString = "${payments.recall.send-retry.interval:PT30S}")
    public void run() {
        sweeper.sweep();
    }
}
