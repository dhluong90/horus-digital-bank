package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import org.springframework.scheduling.annotation.Scheduled;

/** Announces the occurrences of standing instructions whose day has come (#312). */
public class StandingInstructionJob {

    private final StandingInstructionUseCase instructions;
    private final int batch;

    public StandingInstructionJob(StandingInstructionUseCase instructions, int batch) {
        this.instructions = instructions;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.scheduling.occurrences.initial-delay:PT30S}",
            fixedDelayString = "${payments.scheduling.occurrences.interval:PT30S}")
    public void run() {
        instructions.announceDue(batch);
    }
}
