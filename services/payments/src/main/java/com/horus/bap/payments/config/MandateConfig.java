package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.in.kafka.MandateEventConsumer;
import com.horus.bap.payments.adapter.out.acl.RestMandateHub;
import com.horus.bap.payments.adapter.out.outbox.OutboxMandateEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcMandateStore;
import com.horus.bap.payments.application.port.in.MandateNoticeUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.MandateEvents;
import com.horus.bap.payments.application.port.out.MandateHub;
import com.horus.bap.payments.application.port.out.MandateStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.AlertService;
import com.horus.bap.payments.application.service.MandateService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** GIRO direct debits (#313, #314): the hub client, the store, the events, the service and the consumer of the hub's mandate events. */
@Configuration
@EnableConfigurationProperties(MandateProperties.class)
class MandateConfig {

    @Bean
    @ConditionalOnMissingBean
    MandateHub mandateHub(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, ObjectMapper json) {
        return new RestMandateHub(RestClient.builder(), p.hub().url(), p.hub().connectTimeout(), p.hub().readTimeout(), aclTokenProvider,
                json);
    }

    @Bean
    MandateStore mandateStore(JdbcClient jdbc) {
        return new JdbcMandateStore(jdbc);
    }

    @Bean
    MandateEvents mandateEvents(Outbox outbox) {
        return new OutboxMandateEvents(outbox);
    }

    @Bean
    MandateService mandateService(MandateHub hub, MandateStore store, CustomerStepUp stepUp, MandateEvents events, AlertService alerts,
                                  Transactions tx, Clock clock, MandateProperties p, PaymentsProperties payments) {
        return new MandateService(hub, store, stepUp, events, alerts, tx, clock,
                new MandateService.Actions(p.approveAction(), p.raiseLimitAction(), p.cancelAction()), p.recentDebits(),
                java.time.ZoneId.of(payments.businessZone()));
    }

    @Bean
    @ConditionalOnProperty(prefix = "payments.v2.hub-events", name = "consumer-enabled", havingValue = "true")
    MandateEventConsumer mandateEventConsumer(MandateService notices, ObjectMapper json) {
        return new MandateEventConsumer(notices, json);
    }
}
