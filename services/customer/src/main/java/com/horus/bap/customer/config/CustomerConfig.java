package com.horus.bap.customer.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customer.adapter.out.iam.IamProperties;
import com.horus.bap.customer.adapter.out.iam.RestPayeeStepUp;
import com.horus.bap.customer.application.port.in.PayeeUseCase;
import com.horus.bap.customer.application.port.out.PayeeStepUp;
import com.horus.bap.customer.application.service.PayeeService;
import java.time.Clock;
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
import com.horus.bap.customer.adapter.out.persistence.screening.HmacSeal;
import com.horus.bap.customer.adapter.out.persistence.screening.IdempotentOnce;
import com.horus.bap.customer.adapter.out.persistence.screening.JdbcScreeningStore;
import com.horus.bap.customer.adapter.out.persistence.screening.TransactionTx;
import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase;
import com.horus.bap.customer.application.service.screening.ScreeningPolicy;
import com.horus.bap.customer.application.service.screening.ScreeningService;
import java.net.http.HttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({NotifyProperties.class, NricProperties.class, PayeeProperties.class, IamProperties.class, ContactProperties.class,
        RescreenProperties.class})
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
    CustomerService customerService(CustomerStore store, NotificationPort notify, EventPublisher events, ContactProperties contact) {
        return new CustomerService(store, notify, events, () -> Ulid.prefixed("alt"),
                new com.horus.bap.customer.application.service.ContactSettings(contact.bankName(), contact.visiblePrefix(), contact.visibleSuffix()));
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "cus_idempotency"), new TransactionTemplate(tm), json);
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PayeeUseCase payeeUseCase(CustomerStore store, EventPublisher events, Clock clock, PayeeProperties props) {
        return new PayeeService(store, events, clock, () -> Ulid.prefixed("pye"), () -> Ulid.prefixed("pau"),
                new PayeeService.Limits(props.maxPerCustomer(), props.maxNameLength()));
    }

    /** The token of client customer-svc, used only to spend a customer's step-up at iam. */
    @Bean
    PayeeStepUp payeeStepUp(IamProperties p, Clock clock, ObjectMapper json, Environment env) {
        ServiceTokenProvider tokens = new ServiceTokenProvider(p.tokenUri(), p.clientId(), p.clientSecret(), RestClient.builder(), clock,
                ServiceTokenLimits.from(env));
        return new RestPayeeStepUp(RestClient.builder(), p.url(), p.connectTimeout(), p.readTimeout(), tokens, json);
    }

    /** Cases, holds and maker-checker dispositions of ADR-0012. The module is self-contained: its tables are cus_party_hold, cus_screening_case, cus_control_*. */
    @Bean
    ScreeningUseCase screeningUseCase(JdbcClient jdbc, ObjectMapper json, IdempotentExecutor idempotent, PlatformTransactionManager tm,
                                      Clock clock, RescreenProperties p) {
        if (p.hashKey() == null || p.hashKey().isBlank()) {
            throw new IllegalStateException("customer.rescreen.hash-key (CUSTOMER_RESCREEN_HASH_KEY) is required: it seals maker-checker proposals");
        }
        ScreeningPolicy policy = new ScreeningPolicy(p.bankProfile(), p.roles().mode(), p.roles().operator(), p.roles().analyst(),
                p.roles().approver(), p.actions(), p.interimHold().enabled() ? p.interimHold().minClass() : null);
        return new ScreeningService(new JdbcScreeningStore(jdbc, json), new IdempotentOnce(idempotent), new TransactionTx(new TransactionTemplate(tm)),
                clock, policy, () -> Ulid.prefixed("cas"), () -> Ulid.prefixed("chg"), () -> Ulid.prefixed("hld"), () -> Ulid.prefixed("cau"),
                new HmacSeal(p.hashKey()));
    }
}
