package com.horus.bap.paymenthubacl.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymenthubacl.adapter.out.outbox.OutboxHubEvents;
import com.horus.bap.paymenthubacl.adapter.out.persistence.JdbcAnswerStore;
import com.horus.bap.paymenthubacl.adapter.out.persistence.JdbcMessageLog;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymenthubacl.adapter.out.simulated.AdvanceableClock;
import com.horus.bap.paymenthubacl.adapter.out.simulated.RestSimulatedCoreLink;
import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedCoreLink;
import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedHub;
import com.horus.bap.paymenthubacl.adapter.out.simulated.SimulatedHubProperties;
import com.horus.bap.paymenthubacl.application.port.in.HubInbound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.application.service.OrderReportService;
import com.horus.bap.paymenthubacl.application.service.PaymentHubService;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({PaymentHubAclProperties.class, SimulatedHubProperties.class})
class PaymentHubAclConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return new AdvanceableClock(); // the system clock until the simulator's control API moves it (#353)
    }

    /** The backend chosen by the bank profile ({@code acl.paymentHub.backend}); the MVP has only {@code simulated}. */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "acl.payment-hub", name = "backend", havingValue = "simulated")
    SimulatedHub simulatedHub(SimulatedHubProperties props, ObjectProvider<HubInbound> inbound, Clock clock, SimulatedCoreLink core) {
        return new SimulatedHub(props, inbound::getObject, clock, core);
    }

    /** The link to the simulated core (#348), simulator-only and off unless {@code acl.payment-hub.simulated.core-link.enabled=true}. */
    @Bean
    @Profile(SimulatorGuard.PROFILE)
    @ConditionalOnProperty(prefix = "acl.payment-hub.simulated.core-link", name = "enabled", havingValue = "true")
    SimulatedCoreLink restSimulatedCoreLink(SimulatedHubProperties props, ObjectProvider<RestClient.Builder> builders, Clock clock,
                                         Environment env) {
        RestClient.Builder builder = builders.getIfAvailable(RestClient::builder);
        SimulatedHubProperties.CoreLink link = props.coreLink();
        if (link.baseUrl() == null || link.baseUrl().isBlank()) {
            throw new IllegalStateException("acl.payment-hub.simulated.core-link.base-url is required when the core link is on");
        }
        ServiceTokenProvider tokens = new ServiceTokenProvider(link.tokenUri(), link.clientId(), link.clientSecret(), builder.clone(), clock,
                ServiceTokenLimits.from(env));
        return new RestSimulatedCoreLink(builder.clone(), link.baseUrl(), link.timeout(), tokens);
    }

    /** Without the link the hub keeps no books: no funds check and no booking. */
    @Bean
    @ConditionalOnMissingBean
    SimulatedCoreLink simulatedCoreLinkOff() {
        return SimulatedCoreLink.OFF;
    }

    @Bean
    OrderReportService orderReportService(PaymentHubBackend backend, JdbcClient jdbc, Clock clock, PaymentHubAclProperties props) {
        return new OrderReportService(backend, new JdbcMessageLog(jdbc, clock), clock, props.reportSnapshotLifetime(), props.reportOursOnlyGrace());
    }

    @Bean
    PaymentHubService paymentHubService(PaymentHubBackend backend, JdbcClient jdbc, Outbox outbox, ObjectMapper json,
                                        PlatformTransactionManager tm, Clock clock, PaymentHubAclProperties props) {
        return new PaymentHubService(backend, new JdbcMessageLog(jdbc, clock), new OutboxHubEvents(outbox),
                new JdbcAnswerStore(new Idempotency(jdbc, "pha_idempotency"), json), new TransactionTemplate(tm), clock,
                () -> Ulid.prefixed("rcl"), props.pollSchedule(), props.validUntilGrace(), props.trackingVisibility());
    }
}
