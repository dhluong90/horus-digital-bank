package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.in.scheduler.MoneyLockReleaseJob;
import com.horus.bap.payments.adapter.out.acl.RestCoreLiens;
import com.horus.bap.payments.adapter.out.outbox.OutboxMoneyLockEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcMoneyLockStore;
import com.horus.bap.payments.application.port.in.MoneyLockUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.MoneyLockEvents;
import com.horus.bap.payments.application.port.out.MoneyLockStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.MoneyLockPolicy;
import com.horus.bap.payments.application.service.MoneyLockService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** Money Lock (#306): the store, the core-acl liens client, the events and the release job. */
@Configuration
@EnableConfigurationProperties(MoneyLockProperties.class)
class MoneyLockConfig {

    @Bean
    MoneyLockStore moneyLockStore(JdbcClient jdbc) {
        return new JdbcMoneyLockStore(jdbc);
    }

    @Bean
    MoneyLockEvents moneyLockEvents(Outbox outbox) {
        return new OutboxMoneyLockEvents(outbox);
    }

    @Bean
    @ConditionalOnMissingBean
    CoreLiens coreLiens(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, ObjectMapper json) {
        return new RestCoreLiens(RestClient.builder(), p.core().url(), p.core().connectTimeout(), p.core().readTimeout(),
                aclTokenProvider, json);
    }

    @Bean
    MoneyLockUseCase moneyLockUseCase(MoneyLockStore store, CoreLiens liens, CoreAccounts accounts, CustomerStepUp stepUp,
                                      MoneyLockEvents events, Transactions tx, Clock clock, MoneyLockProperties p,
                                      com.horus.bap.payments.application.service.AlertService alerts) {
        return new MoneyLockService(store, liens, accounts, stepUp, events, tx, clock,
                new MoneyLockPolicy(p.enabled(), p.unlockWait(), p.unlockAction(), p.releaseLease(), p.placingStaleAfter()), alerts);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.money-lock", name = "enabled", havingValue = "true")
    static class Release {
        @Bean
        MoneyLockReleaseJob moneyLockReleaseJob(MoneyLockUseCase locks, MoneyLockProperties p) {
            return new MoneyLockReleaseJob(locks, p.releaseBatch());
        }
    }
}
