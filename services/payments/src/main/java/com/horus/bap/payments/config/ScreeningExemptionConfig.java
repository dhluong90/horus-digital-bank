package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.out.outbox.OutboxScreeningExemptionEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcScreeningExemptionStore;
import com.horus.bap.payments.application.port.in.ScreeningExemptionUseCase;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.ScreeningExemptionEvents;
import com.horus.bap.payments.application.port.out.ScreeningExemptionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.ScreeningExemptionService;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The audit of an own-account screening exemption (#309, D-110). */
@Configuration
@EnableConfigurationProperties(ScreeningExemptionProperties.class)
class ScreeningExemptionConfig {

    @Bean
    ScreeningExemptionStore screeningExemptionStore(JdbcClient jdbc) {
        return new JdbcScreeningExemptionStore(jdbc);
    }

    @Bean
    ScreeningExemptionEvents screeningExemptionEvents(Outbox outbox) {
        return new OutboxScreeningExemptionEvents(outbox);
    }

    @Bean
    ScreeningExemptionUseCase screeningExemptionUseCase(OrderV2Store orders, ScreeningExemptionStore store, ScreeningExemptionEvents events,
                                                        Transactions tx, Clock clock, ScreeningExemptionProperties p) {
        return new ScreeningExemptionService(orders, store, events, tx, clock, p.paymentTypes(), p.ruleId(), p.ownAccountProducts());
    }
}
