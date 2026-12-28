package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.out.outbox.OutboxHeldPaymentEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcHeldPaymentDecisionStore;
import com.horus.bap.payments.application.port.in.HeldPaymentTimes;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.HeldPaymentDecisionStore;
import com.horus.bap.payments.application.port.out.HeldPaymentEvents;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.service.HeldPaymentService;
import com.horus.bap.payments.application.service.HeldPaymentSteps;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** The two-person decision on a payment held for a check (#676): the store, the events and the service. */
@Configuration
class HeldPaymentDecisionConfig {

    @Bean
    HeldPaymentDecisionStore heldPaymentDecisionStore(JdbcClient jdbc, PlatformTransactionManager transactions) {
        return new JdbcHeldPaymentDecisionStore(jdbc, transactions);
    }

    @Bean
    HeldPaymentEvents heldPaymentEvents(Outbox outbox) {
        return new OutboxHeldPaymentEvents(outbox);
    }

    @Bean
    HeldPaymentSteps heldPaymentSteps(HeldPaymentDecisionStore store, HeldPaymentStore holds, HeldPaymentEvents events) {
        return new HeldPaymentSteps(store, holds, events);
    }

    @Bean
    HeldPaymentService heldPaymentService(HeldPaymentDecisionStore store, HeldPaymentStore holds, HeldPaymentTimes times,
                                          HeldPaymentSteps steps, OrderV2Store orders, OrderV2UseCase transitions,
                                          com.horus.bap.payments.application.service.OrderV2Policy policy) {
        return new HeldPaymentService(store, holds, times, steps, orders, transitions, policy);
    }
}
