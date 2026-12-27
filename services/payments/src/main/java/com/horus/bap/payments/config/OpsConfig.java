package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.in.web.OpsIdempotency;
import com.horus.bap.payments.adapter.out.acl.RestHubOrderReports;
import com.horus.bap.payments.adapter.out.outbox.OutboxOpsEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcMatchStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcMoneyCaseStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcRepairStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcTraceStore;
import com.horus.bap.payments.application.port.in.MatchUseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.RepairUseCase;
import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.application.port.out.HubOrderReports;
import com.horus.bap.payments.application.port.out.HubStatusReads;
import com.horus.bap.payments.application.port.out.MatchStore;
import com.horus.bap.payments.application.port.out.MoneyCaseStore;
import com.horus.bap.payments.application.port.out.OpsEvents;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.RepairStore;
import com.horus.bap.payments.application.port.out.TraceStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.AlertService;
import com.horus.bap.payments.application.service.MatchService;
import com.horus.bap.payments.application.service.RepairService;
import com.horus.bap.payments.application.service.MaskedPayees;
import com.horus.bap.payments.application.service.TraceService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** Payments operations (#328 to #330): the repair queue, search and trace, reconciliation. */
@Configuration
@EnableConfigurationProperties(OpsProperties.class)
class OpsConfig {

    @Bean
    OpsAccess opsAccess(OperatorSession session, OpsProperties props) {
        return new OpsAccess(session, props);
    }

    @Bean
    OpsSla opsSla(OpsProperties props, Clock clock) {
        return new OpsSla(props, clock);
    }

    @Bean
    OpsIdempotency opsIdempotency(Idempotency idempotency, ObjectMapper json) {
        return new OpsIdempotency(idempotency, json);
    }

    @Bean
    @ConditionalOnMissingBean
    RepairStore repairStore(JdbcClient jdbc) {
        return new JdbcRepairStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    MoneyCaseStore moneyCaseStore(JdbcClient jdbc) {
        return new JdbcMoneyCaseStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    TraceStore traceStore(JdbcClient jdbc) {
        return new JdbcTraceStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    MatchStore matchStore(JdbcClient jdbc, ObjectMapper json) {
        return new JdbcMatchStore(jdbc, json);
    }

    @Bean
    @ConditionalOnMissingBean
    OpsEvents opsEvents(Outbox outbox) {
        return new OutboxOpsEvents(outbox);
    }

    /** Only the status question of the hub: the repair queue has no way to submit (D-082). */
    @Bean
    @ConditionalOnMissingBean
    HubStatusReads hubStatusReads(PaymentHub hub) {
        return hub::status;
    }

    @Bean
    @ConditionalOnMissingBean
    HubOrderReports hubOrderReports(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider) {
        return new RestHubOrderReports(RestClient.builder(), p.hub().url(), p.hub().connectTimeout(), p.hub().readTimeout(), aclTokenProvider);
    }

    @Bean
    RepairService repairService(RepairStore store, MoneyCaseStore moneyCases, OpsEvents events, HubStatusReads hub, OrderV2UseCase orders,
                                TraceStore traceStore, Transactions tx, OpsProperties props, AlertService alerts) {
        return new RepairService(store, moneyCases, events, hub, orders, traceStore, tx, props, alerts);
    }

    @Bean
    TraceUseCase traceUseCase(TraceStore store, Transactions tx, OpsProperties props, Clock clock, MaskedPayees payees) {
        return new TraceService(store, tx, props, clock, payees);
    }

    @Bean
    MatchUseCase matchUseCase(MatchStore store, HubOrderReports reports, RepairUseCase repair, RepairStore repairStore, MoneyCaseStore moneyCases,
                              OpsEvents events, Transactions tx, OpsProperties props, Clock clock, PaymentsProperties payments) {
        return new MatchService(store, reports, repair, repairStore, moneyCases, events, tx, props, clock, java.time.ZoneId.of(payments.businessZone()));
    }
}
