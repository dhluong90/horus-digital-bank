package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.in.scheduler.CustomerLimitApplyJob;
import com.horus.bap.payments.adapter.out.outbox.OutboxCustomerLimitEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcCustomerLimitStore;
import com.horus.bap.payments.application.port.in.CustomerLimitUseCase;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.application.port.out.CustomerLimitEvents;
import com.horus.bap.payments.application.port.out.CustomerLimitStore;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.CustomerLimitPolicy;
import com.horus.bap.payments.application.service.CustomerLimitService;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Customer-set lower limits (#300): the store, the events, the service and the job that applies a raise when its wait has elapsed. */
@Configuration
@EnableConfigurationProperties(CustomerLimitProperties.class)
class CustomerLimitConfig {

    @Bean
    CustomerLimitStore customerLimitStore(JdbcClient jdbc) {
        return new JdbcCustomerLimitStore(jdbc);
    }

    @Bean
    CustomerLimitEvents customerLimitEvents(Outbox outbox) {
        return new OutboxCustomerLimitEvents(outbox);
    }

    @Bean
    CustomerLimitUseCase customerLimitUseCase(CustomerLimitStore store, BankLimitStore bankCaps, LimitStore counters, CustomerStepUp stepUp,
                                              CustomerLimitEvents events, Transactions tx, Clock clock, PaymentsProperties props,
                                              CustomerLimitProperties p, com.horus.bap.payments.application.service.LimitTypes types,
                                              com.horus.bap.payments.application.service.AlertService alerts) {
        return new CustomerLimitService(store, bankCaps, counters, stepUp, events, tx, clock, ZoneId.of(props.businessZone()),
                new CustomerLimitPolicy(p.enabled(), p.limitTypes().stream().map(types::canonical).collect(java.util.stream.Collectors.toUnmodifiableSet()),
                        p.currency(), p.raiseWait(), p.raiseAction()), types, alerts);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.customer-limits", name = "enabled", havingValue = "true")
    static class Apply {
        @Bean
        CustomerLimitApplyJob customerLimitApplyJob(CustomerLimitUseCase limits, CustomerLimitProperties p) {
            return new CustomerLimitApplyJob(limits, p.applyBatch());
        }
    }
}
