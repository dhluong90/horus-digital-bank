package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.out.outbox.OutboxHeldPaymentEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcHeldPaymentStore;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.HeldPaymentEvents;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.service.HeldPaymentService;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** The two-person decision on a payment held for a check: the store, the events and the service, which is also the order's hold hook. */
@Configuration
@EnableConfigurationProperties(HeldPaymentProperties.class)
class HeldPaymentConfig {

    @Bean
    HeldPaymentStore heldPaymentStore(JdbcClient jdbc, PlatformTransactionManager transactions) {
        return new JdbcHeldPaymentStore(jdbc, transactions);
    }

    @Bean
    HeldPaymentEvents heldPaymentEvents(Outbox outbox) {
        return new OutboxHeldPaymentEvents(outbox);
    }

    @Bean
    HeldPaymentService heldPaymentService(HeldPaymentStore store, HeldPaymentEvents events, OrderV2Store orders, OrderV2UseCase transitions,
                                          HeldPaymentProperties props) {
        return new HeldPaymentService(store, events, orders, transitions, Duration.ofHours(props.expiryHours()));
    }
}
