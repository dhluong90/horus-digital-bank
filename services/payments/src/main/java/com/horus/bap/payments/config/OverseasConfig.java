package com.horus.bap.payments.config;

import com.horus.bap.payments.adapter.in.scheduler.OverseasOverdueJob;
import com.horus.bap.payments.adapter.out.persistence.JdbcFxQuoteStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcTrackingStore;
import com.horus.bap.payments.application.port.in.FxQuoteUseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.FxQuoteStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.TrackingStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.FxQuoteService;
import com.horus.bap.payments.application.service.OrderV2Policy;
import com.horus.bap.payments.application.service.OverseasOrders;
import com.horus.bap.payments.application.service.OverseasPolicy;
import com.horus.bap.payments.application.service.OverseasTrackingService;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import tools.jackson.databind.ObjectMapper;

/** Overseas payments (M6, #333 to #336): the firm quote, the corridor rules on an order, and tracking. */
@Configuration
@EnableConfigurationProperties({OverseasProperties.class, CreditorBindingProperties.class})
class OverseasConfig {

    @Bean
    OverseasPolicy overseasPolicy(OverseasProperties p) {
        return p.policy();
    }

    @Bean
    FxQuoteStore fxQuoteStore(JdbcClient jdbc, ObjectMapper json) {
        return new JdbcFxQuoteStore(jdbc, json);
    }

    @Bean
    TrackingStore trackingStore(JdbcClient jdbc) {
        return new JdbcTrackingStore(jdbc);
    }

    @Bean
    FxQuoteUseCase fxQuoteUseCase(OverseasPolicy policy, OrderV2Policy orders, PaymentHub hub, CoreAccounts accounts, FxQuoteStore quotes,
                                  Transactions tx, Clock clock, OverseasProperties p, PaymentsProperties payments) {
        return new FxQuoteService(policy, orders, hub, accounts, quotes, tx, clock, p.quoteRetention(), ZoneId.of(payments.businessZone()));
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
    com.horus.bap.commons.binding.CreditorKeys creditorKeys(CreditorBindingProperties properties) {
        return properties.keysFile() == null || properties.keysFile().isBlank() ? com.horus.bap.commons.binding.CreditorKeys.none()
                : new com.horus.bap.commons.binding.FileCreditorKeys(java.nio.file.Path.of(properties.keysFile()));
    }

    @Bean
    OverseasOrders overseasOrders(OverseasPolicy policy, OrderV2Policy orders, FxQuoteStore quotes, OrderV2Store store,
                                  ProxyLookupUseCase lookups, BillReferenceProtector seal, com.horus.bap.commons.binding.CreditorKeys keys,
                                  io.micrometer.core.instrument.MeterRegistry meters) {
        return new OverseasOrders(policy, orders, quotes, store, lookups, seal, keys, meters);
    }

    @Bean
    OverseasTrackingUseCase overseasTrackingUseCase(OverseasPolicy policy, OrderV2Store orders, TrackingStore tracking,
                                                    OrderV2UseCase orderUseCase, EventPublisher events, Transactions tx, Clock clock,
                                                    PaymentsProperties payments, BusinessCalendar calendar) {
        return new OverseasTrackingService(policy, orders, tracking, orderUseCase, events, tx, clock, ZoneId.of(payments.businessZone()),
                calendar);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.overseas.sweep", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class Sweep {
        @Bean
        OverseasOverdueJob overseasOverdueJob(OverseasTrackingUseCase tracking, OverseasProperties p) {
            return new OverseasOverdueJob(tracking, p.sweep().batch());
        }
    }
}
