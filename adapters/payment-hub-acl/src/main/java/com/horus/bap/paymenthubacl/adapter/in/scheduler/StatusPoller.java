package com.horus.bap.paymenthubacl.adapter.in.scheduler;

import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Asks the hub for the status of open orders of tenants whose hub does not push statuses (poll-only mode). */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "acl.payment-hub", name = "poll-enabled", havingValue = "true", matchIfMissing = true)
class StatusPoller {

    private static final Logger LOG = LoggerFactory.getLogger(StatusPoller.class);

    private final PaymentHubUseCase hub;

    StatusPoller(PaymentHubUseCase hub) {
        this.hub = hub;
    }

    @Scheduled(fixedDelayString = "${acl.payment-hub.poll-interval:2s}")
    void poll() {
        try {
            int found = hub.pollOpenOrders();
            if (found > 0) {
                LOG.info("Status poll found {} new hub statuses", found);
            }
        } catch (RuntimeException e) {
            LOG.warn("Status poll failed, retrying next round: {}", e.toString());
        }
    }
}
