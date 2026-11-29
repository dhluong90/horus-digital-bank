package com.horus.bap.ledger.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.ledger.adapter.out.core.CoreProperties;
import com.horus.bap.ledger.adapter.out.core.CoreRestAdapter;
import com.horus.bap.ledger.adapter.out.outbox.OutboxEventPublisher;
import com.horus.bap.ledger.adapter.out.persistence.JdbcLedgerStore;
import com.horus.bap.ledger.application.port.out.CorePort;
import com.horus.bap.ledger.application.port.out.EventPublisher;
import com.horus.bap.ledger.application.port.out.LedgerStore;
import com.horus.bap.ledger.application.service.LedgerService;
import java.net.http.HttpClient;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(CoreProperties.class)
class LedgerConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    LedgerStore ledgerStore(JdbcClient jdbc) {
        return new JdbcLedgerStore(jdbc);
    }

    @Bean
    CorePort corePort(CoreProperties props) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(props.connectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(props.readTimeout());
        return new CoreRestAdapter(RestClient.builder().baseUrl(props.url()).requestFactory(factory).build());
    }

    @Bean
    EventPublisher eventPublisher(Outbox outbox) {
        return new OutboxEventPublisher(outbox);
    }

    @Bean
    LedgerService ledgerService(LedgerStore store, CorePort core, EventPublisher events, Clock clock) {
        return new LedgerService(store, core, events, () -> Ulid.prefixed("hld"),
                () -> Ulid.prefixed("jnl"), () -> Ulid.prefixed("aud"), clock);
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "led_idempotency"), new TransactionTemplate(tm), json);
    }
}
