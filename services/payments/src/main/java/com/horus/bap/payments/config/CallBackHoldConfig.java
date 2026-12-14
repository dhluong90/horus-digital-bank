package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.in.scheduler.CallBackHoldExpiryJob;
import com.horus.bap.payments.adapter.out.outbox.OutboxCallBackHoldEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcCallBackHoldStore;
import com.horus.bap.payments.application.port.in.CallBackHoldUseCase;
import com.horus.bap.payments.application.port.out.CallBackHoldEvents;
import com.horus.bap.payments.application.port.out.CallBackHoldStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.CallBackHoldService;
import com.horus.bap.payments.application.service.OrderLimits;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The call-back hold (#304): the store, the events, the service and the expiry job. */
@Configuration
@EnableConfigurationProperties(CallBackHoldProperties.class)
class CallBackHoldConfig {

    @Bean
    CallBackHoldStore callBackHoldStore(JdbcClient jdbc) {
        return new JdbcCallBackHoldStore(jdbc);
    }

    @Bean
    CallBackHoldEvents callBackHoldEvents(Outbox outbox) {
        return new OutboxCallBackHoldEvents(outbox);
    }

    @Bean
    CallBackHoldUseCase callBackHoldUseCase(CallBackHoldStore store, CallBackHoldEvents events, OrderLimits limits, Transactions tx, Clock clock) {
        return new CallBackHoldService(store, events, limits, tx, clock);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.callback-hold", name = "expiry-sweep", havingValue = "true", matchIfMissing = true)
    static class Expiry {
        @Bean
        CallBackHoldExpiryJob callBackHoldExpiryJob(CallBackHoldUseCase holds, CallBackHoldProperties p) {
            return new CallBackHoldExpiryJob(holds, p.batch());
        }
    }
}
