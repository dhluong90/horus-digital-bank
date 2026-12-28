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
@EnableConfigurationProperties({OpsProperties.class, MatchScheduleProperties.class})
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
    com.horus.bap.payments.application.port.out.MatchScheduleStore matchScheduleStore(JdbcClient jdbc) {
        return new com.horus.bap.payments.adapter.out.persistence.JdbcMatchScheduleStore(jdbc);
    }

    /** The tenants the daily match runs for: those with orders, unless a bank's own source is a bean of this type. */
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(com.horus.bap.payments.application.port.out.MatchScheduleStore.Tenants.class)
    com.horus.bap.payments.application.port.out.MatchScheduleStore.Tenants matchTenants(JdbcClient jdbc) {
        return new com.horus.bap.payments.adapter.out.persistence.JdbcMatchTenants(jdbc);
    }

    @Bean
    com.horus.bap.payments.application.service.DailyMatchService dailyMatchService(
            com.horus.bap.payments.application.port.out.MatchScheduleStore store,
            com.horus.bap.payments.application.port.out.MatchScheduleStore.Tenants tenants, MatchUseCase match,
            com.horus.bap.payments.config.MatchScheduleProperties props, Clock clock, PaymentsProperties payments) {
        return new com.horus.bap.payments.application.service.DailyMatchService(store, tenants, match, props, clock,
                java.time.ZoneId.of(payments.businessZone()));
    }

    @org.springframework.context.annotation.Configuration
    static class DailyMatchJobs {
        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "payments.ops.match-schedule", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        com.horus.bap.payments.adapter.in.scheduler.DailyMatchJob dailyMatchJob(com.horus.bap.payments.application.service.DailyMatchService daily,
                com.horus.bap.payments.config.MatchScheduleProperties props,
                @org.springframework.beans.factory.annotation.Value("${payments.ops.match-schedule.initial-delay:PT30S}") java.time.Duration initialDelay) {
            return new com.horus.bap.payments.adapter.in.scheduler.DailyMatchJob(daily, initialDelay, props.tick());
        }
    }

    @Bean
    MatchUseCase matchUseCase(MatchStore store, HubOrderReports reports, RepairUseCase repair, RepairStore repairStore, MoneyCaseStore moneyCases,
                              OpsEvents events, Transactions tx, OpsProperties props, Clock clock, PaymentsProperties payments) {
        return new MatchService(store, reports, repair, repairStore, moneyCases, events, tx, props, clock, java.time.ZoneId.of(payments.businessZone()));
    }
}
