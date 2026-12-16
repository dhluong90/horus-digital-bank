package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.out.acl.RestCoreEntries;
import com.horus.bap.payments.adapter.out.acl.RestHubRecalls;
import com.horus.bap.payments.adapter.out.outbox.OutboxM4Events;
import com.horus.bap.payments.adapter.out.persistence.JdbcAlertStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcOrderReferences;
import com.horus.bap.payments.adapter.out.persistence.JdbcRecallStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore;
import com.horus.bap.payments.adapter.in.scheduler.RecallSendSweepJob;
import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.in.HubAdvices;
import com.horus.bap.payments.application.port.in.OrderReturnHooks;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.AlertStore;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.OrderReferences;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.ReturnStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.ActivityService;
import com.horus.bap.payments.application.service.AlertService;
import com.horus.bap.payments.application.service.HubAdviceService;
import com.horus.bap.payments.application.service.RecallSendSweeper;
import com.horus.bap.payments.application.service.RecallService;
import com.horus.bap.payments.application.service.ReturnService;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

/** Returns, recalls, alerts and activity (#318 to #322): stores, the two ACL clients, the services and their settings. */
@Configuration
@EnableConfigurationProperties({M4Properties.Recall.class, M4Properties.RecallSend.class, M4Properties.Activity.class, M4Properties.Alerts.class})
class M4Config {

    @Bean
    ReturnStore returnStore(JdbcClient jdbc) {
        return new JdbcReturnStore(jdbc);
    }

    @Bean
    RecallStore recallStore(JdbcClient jdbc) {
        return new JdbcRecallStore(jdbc);
    }

    @Bean
    AlertStore alertStore(JdbcClient jdbc) {
        return new JdbcAlertStore(jdbc);
    }

    @Bean
    OrderReferences orderReferences(JdbcClient jdbc) {
        return new JdbcOrderReferences(jdbc);
    }

    @Bean
    M4Events m4Events(Outbox outbox) {
        return new OutboxM4Events(outbox);
    }

    @Bean
    @ConditionalOnMissingBean
    CoreEntries coreEntries(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider) {
        return new RestCoreEntries(RestClient.builder(), p.core().url(), p.core().connectTimeout(), p.core().readTimeout(), aclTokenProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    HubRecalls hubRecalls(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider) {
        return new RestHubRecalls(RestClient.builder(), p.hub().url(), p.hub().connectTimeout(), p.hub().readTimeout(), aclTokenProvider);
    }

    @Bean
    AlertService alertService(AlertStore store, M4Events events, M4Properties.Alerts props) {
        return new AlertService(store, events, props);
    }

    @Bean
    RecallUseCase recallUseCase(RecallStore store, OrderV2Store orders, HubRecalls hub, M4Events events, Transactions tx, Clock clock,
                                M4Properties.Recall props, M4Properties.RecallSend retry) {
        return new RecallService(store, orders, hub, events, tx, clock, props, retry);
    }

    @Bean
    RecallSendSweeper recallSendSweeper(RecallStore store, RecallUseCase recalls, Transactions tx, Clock clock,
                                        M4Properties.RecallSend retry) {
        return new RecallSendSweeper(store, recalls, tx, clock, retry);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.recall.send-retry", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class SendJob {
        @Bean
        RecallSendSweepJob recallSendSweepJob(RecallSendSweeper sweeper) {
            return new RecallSendSweepJob(sweeper);
        }
    }

    @Bean
    OrderReturnHooks orderReturnHooks(ReturnStore returns, RecallStore recalls, AlertService alerts) {
        return new ReturnService(returns, recalls, alerts);
    }

    @Bean
    HubAdvices hubAdvices(CoreAccounts accounts, AlertService alerts, RecallUseCase recalls, Transactions tx) {
        return new HubAdviceService(accounts, alerts, recalls, tx);
    }

    @Bean
    ActivityUseCase activityUseCase(CoreEntries core, OrderReferences references, OrderV2Store orders, RecallStore recalls, Clock clock,
                                    PaymentsProperties props, M4Properties.Activity activity) {
        return new ActivityService(core, references, orders, recalls, clock, ZoneId.of(props.businessZone()), activity);
    }
}
