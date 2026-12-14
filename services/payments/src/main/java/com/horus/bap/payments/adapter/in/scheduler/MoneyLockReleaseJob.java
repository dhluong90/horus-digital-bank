package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.MoneyLockUseCase;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Frees the funds of every Money Lock whose unlock wait has elapsed (D-102). Each claimed lock is released in its own tenant, and
 * only when it holds a recorded step-up proof; the same run sweeps locks stuck in PLACING. The first run waits {@code payments.money-lock.initial-delay}
 * after start-up so the core connection and the schema are ready; the core call is outside any transaction and is repeated until it succeeds.
 */
public class MoneyLockReleaseJob {

    private final MoneyLockUseCase locks;
    private final int batch;

    public MoneyLockReleaseJob(MoneyLockUseCase locks, int batch) {
        this.locks = locks;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.money-lock.initial-delay:PT30S}",
            fixedDelayString = "${payments.money-lock.release-interval:10s}")
    public void run() {
        locks.releaseDue(batch);
        locks.reconcilePlacing(batch);
    }
}
