package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.port.in.CallBackHoldUseCase;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Expires every call-back hold past {@code holdExpiresAt}: the payment's hold ends EXPIRED, the limit reservation is released and the
 * audit row names the system as the actor (#304). The payment-process wait does the same through {@code :settle}; whichever comes first wins.
 */
public class CallBackHoldExpiryJob {

    private final CallBackHoldUseCase holds;
    private final int batch;

    public CallBackHoldExpiryJob(CallBackHoldUseCase holds, int batch) {
        this.holds = holds;
        this.batch = batch;
    }

    @Scheduled(initialDelayString = "${payments.callback-hold.initial-delay:PT30S}",
            fixedDelayString = "${payments.callback-hold.expiry-interval:30s}")
    public void run() {
        holds.expireDue(batch);
    }
}
