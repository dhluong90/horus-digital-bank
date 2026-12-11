package com.horus.bap.customer.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.customer.adapter.out.notify.NotificationRestAdapter;
import com.horus.bap.customer.adapter.out.notify.NotifyProperties;
import com.horus.bap.customer.adapter.out.outbox.OutboxEventPublisher;
import com.horus.bap.customer.adapter.out.persistence.JdbcCustomerStore;
import com.horus.bap.customer.adapter.out.persistence.JdbcPartyIdentifiers;
import com.horus.bap.customer.application.port.in.ProxyOwnershipUseCase;
import com.horus.bap.customer.application.port.out.PartyIdentifiers;
import com.horus.bap.customer.application.service.NricFingerprint;
import com.horus.bap.customer.application.service.ProxyOwnershipService;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.application.port.out.EventPublisher;
import com.horus.bap.customer.application.port.out.NotificationPort;
import com.horus.bap.customer.application.service.CustomerService;
import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({NotifyProperties.class, NricProperties.class})
class CustomerConfig {

    @Bean
    CustomerStore customerStore(JdbcClient jdbc) {
        return new JdbcCustomerStore(jdbc);
    }

    @Bean
    PartyIdentifiers partyIdentifiers(JdbcClient jdbc) {
        return new JdbcPartyIdentifiers(jdbc);
    }

    @Bean
    ProxyOwnershipUseCase proxyOwnershipUseCase(PartyIdentifiers identifiers, NricProperties nric) {
        return new ProxyOwnershipService(identifiers, new NricFingerprint(nric.keys()));
    }

    @Bean
    NotificationPort notificationPort(NotifyProperties props) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(props.connectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(props.readTimeout());
        return new NotificationRestAdapter(RestClient.builder().baseUrl(props.url()).requestFactory(factory).build());
    }

    @Bean
    EventPublisher eventPublisher(Outbox outbox) {
        return new OutboxEventPublisher(outbox);
    }

    @Bean
    CustomerService customerService(CustomerStore store, NotificationPort notify, EventPublisher events) {
        return new CustomerService(store, notify, events, () -> Ulid.prefixed("alt"));
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "cus_idempotency"), new TransactionTemplate(tm), json);
    }
}
