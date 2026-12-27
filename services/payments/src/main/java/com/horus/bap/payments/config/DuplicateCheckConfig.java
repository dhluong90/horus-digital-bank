package com.horus.bap.payments.config;

import com.horus.bap.payments.adapter.out.persistence.JdbcDuplicateOrderLookup;
import com.horus.bap.payments.application.port.in.DuplicateCheckUseCase;
import com.horus.bap.payments.application.port.out.DuplicateOrderLookup;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.service.DuplicateCheckService;
import com.horus.bap.payments.application.service.MaskedPayees;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Duplicate payment check (#303): the lookup and the service behind {@code GET /api/v2/payment-orders/{id}/duplicate}. */
@Configuration
@EnableConfigurationProperties(DuplicateCheckProperties.class)
class DuplicateCheckConfig {

    @Bean
    DuplicateOrderLookup duplicateOrderLookup(JdbcClient jdbc) {
        return new JdbcDuplicateOrderLookup(jdbc);
    }

    @Bean
    DuplicateCheckUseCase duplicateCheckUseCase(OrderV2Store orders, DuplicateOrderLookup lookup, Clock clock,
                                                 DuplicateCheckProperties props, MaskedPayees payees) {
        return new DuplicateCheckService(orders, lookup, clock, props.window(), payees);
    }
}
