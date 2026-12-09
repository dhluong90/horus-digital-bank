package com.horus.bap.paymenthubacl.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymenthubacl.adapter.out.outbox.OutboxHubEvents;
import com.horus.bap.paymenthubacl.adapter.out.persistence.JdbcAnswerStore;
import com.horus.bap.paymenthubacl.adapter.out.persistence.JdbcMessageLog;
import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedHub;
import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedHubProperties;
import com.horus.bap.paymenthubacl.application.port.in.HubInbound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.application.service.PaymentHubService;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({PaymentHubAclProperties.class, SimulatedHubProperties.class})
class PaymentHubAclConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** The backend chosen by the bank profile ({@code acl.paymentHub.backend}); the MVP has only {@code simulated}. */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "acl.payment-hub", name = "backend", havingValue = "simulated")
    SimulatedHub simulatedHub(SimulatedHubProperties props, ObjectProvider<HubInbound> inbound, Clock clock) {
        return new SimulatedHub(props, inbound::getObject, clock);
    }

    @Bean
    PaymentHubService paymentHubService(PaymentHubBackend backend, JdbcClient jdbc, Outbox outbox, ObjectMapper json,
                                        PlatformTransactionManager tm, Clock clock, PaymentHubAclProperties props) {
        return new PaymentHubService(backend, new JdbcMessageLog(jdbc), new OutboxHubEvents(outbox),
                new JdbcAnswerStore(new Idempotency(jdbc, "pha_idempotency"), json), new TransactionTemplate(tm), clock,
                () -> Ulid.prefixed("rcl"), props.pollSchedule(), props.validUntilGrace());
    }
}
