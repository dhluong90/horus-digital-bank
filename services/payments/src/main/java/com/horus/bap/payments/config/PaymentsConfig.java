package com.horus.bap.payments.config;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.adapter.out.outbox.OutboxEventPublisher;
import com.horus.bap.payments.adapter.out.persistence.JdbcBillerStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcBankLimitStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcControlStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcFastParticipantStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcLimitStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcOrderStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcProxyLookupBudget;
import com.horus.bap.payments.adapter.out.persistence.JdbcProxyLookupStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcRegisteredNameReadAudit;
import com.horus.bap.payments.application.port.out.RegisteredNameReadAudit;
import com.horus.bap.payments.application.port.in.BillerUseCase;
import com.horus.bap.payments.application.port.in.BankLimitUseCase;
import com.horus.bap.payments.application.port.in.ControlUseCase;
import com.horus.bap.payments.application.port.in.FastParticipantUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.FastParticipantStore;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.application.port.out.OrderStore;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.application.service.BillerService;
import com.horus.bap.payments.application.service.BankLimitService;
import com.horus.bap.payments.application.service.ControlService;
import com.horus.bap.payments.application.service.FastParticipantService;
import com.horus.bap.payments.application.service.LimitService;
import com.horus.bap.payments.application.service.OrderService;
import com.horus.bap.payments.application.service.ProxyLookupPolicy;
import com.horus.bap.payments.application.service.ProxyLookupService;
import com.horus.bap.payments.domain.model.qr.SgqrDecoder;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({PaymentsProperties.class, ProxyLookupProperties.class, OwnBankNameProperties.class, BillerProperties.class,
        BillReferenceProperties.class})
class PaymentsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    OrderStore orderStore(JdbcClient jdbc) {
        return new JdbcOrderStore(jdbc);
    }

    @Bean
    EventPublisher eventPublisher(Outbox outbox) {
        return new OutboxEventPublisher(outbox);
    }

    @Bean
    OrderService orderService(OrderStore store, EventPublisher events, Clock clock, PaymentsProperties props) {
        return new OrderService(store, events, clock, ZoneId.of(props.businessZone()));
    }

    @Bean
    ControlStore controlStore(JdbcClient jdbc, tools.jackson.databind.ObjectMapper json) {
        return new JdbcControlStore(jdbc, json);
    }

    @Bean
    ControlUseCase controlUseCase(ControlStore store, EventPublisher events, Clock clock,
                                  com.horus.bap.payments.application.service.SwitchTypes types, BlockProperties blocks) {
        return new ControlService(store, events, clock, Ulid::next, types, blocks.lapse());
    }

    @Bean
    com.horus.bap.payments.application.port.in.BlockCustomerUseCase blockCustomerUseCase(
            com.horus.bap.payments.application.port.out.CustomerDirectory customers, JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.payments.application.service.BlockCustomerService(customers,
            new com.horus.bap.payments.adapter.out.persistence.JdbcCustomerLookupAudit(jdbc), clock, Ulid::next);
    }

    @Bean
    LimitStore limitStore(JdbcClient jdbc) {
        return new JdbcLimitStore(jdbc);
    }

    @Bean
    BankLimitStore bankLimitStore(JdbcClient jdbc) {
        return new JdbcBankLimitStore(jdbc);
    }

    @Bean
    com.horus.bap.payments.application.service.LimitChannels limitChannels(PaymentsProperties props) {
        return new com.horus.bap.payments.application.service.LimitChannels(java.util.Set.copyOf(props.limitChannels()));
    }

    @Bean
    com.horus.bap.payments.application.service.LimitTypes limitTypes(PaymentsProperties props) {
        return new com.horus.bap.payments.application.service.LimitTypes(java.util.Set.copyOf(props.limitTypes()), props.limitTypeAliases());
    }

    @Bean
    BankLimitUseCase bankLimitUseCase(BankLimitStore store, ControlStore audit, EventPublisher events, Clock clock,
                                      com.horus.bap.payments.application.service.LimitChannels channels,
                                      com.horus.bap.payments.application.service.LimitTypes types) {
        return new BankLimitService(store, audit, events, clock, Ulid::next, channels, types);
    }

    @Bean
    LimitService limitUseCase(LimitStore store, BankLimitStore bankCaps,
                              com.horus.bap.payments.application.port.out.CustomerLimitStore customerLimits, EventPublisher events,
                              Clock clock, PaymentsProperties props, com.horus.bap.payments.application.service.LimitChannels channels,
                              com.horus.bap.payments.application.service.LimitTypes types) {
        return new LimitService(store, bankCaps, customerLimits, events, clock, ZoneId.of(props.businessZone()), Ulid::next, channels, types);
    }

    @Bean
    RegisteredNameReadAudit registeredNameReadAudit(JdbcClient jdbc) {
        return new JdbcRegisteredNameReadAudit(jdbc);
    }

    @Bean
    ProxyLookupStore proxyLookupStore(JdbcClient jdbc) {
        return new JdbcProxyLookupStore(jdbc);
    }

    /** The default counts in PostgreSQL; a bean of this type (for example on Redis) replaces it. */
    @Bean
    @ConditionalOnMissingBean
    ProxyLookupBudget proxyLookupBudget(JdbcClient jdbc, PlatformTransactionManager transactions) {
        return new JdbcProxyLookupBudget(jdbc, transactions);
    }

    @Bean
    ProxyLookupUseCase proxyLookupUseCase(ProxyLookupStore store, ProxyLookupBudget budget, ProxyLookupProperties props,
                                          PaymentHub hub, Clock clock, PaymentsProperties payments) {
        ProxyLookupPolicy policy = new ProxyLookupPolicy(props.validity(), props.rateLimit().maxLookups(),
            props.rateLimit().window(), props.methods(), props.onUsBankCodes(), props.qrMethods(),
            props.rateLimit().tenantMaxLookups(), props.rateLimit().maxRechecksPerOrder(),
            props.rateLimit().tenantMaxSavedPayeeReads(), props.rateLimit().tenantMaxPlanReads());
        return new ProxyLookupService(store, budget, policy, hub, clock, Ulid::next, ZoneId.of(payments.businessZone()));
    }

    @Bean
    SgqrDecoder sgqrDecoder() {
        return new SgqrDecoder();
    }

    @Bean
    FastParticipantStore fastParticipantStore(JdbcClient jdbc) {
        return new JdbcFastParticipantStore(jdbc);
    }

    @Bean
    FastParticipantUseCase fastParticipantUseCase(FastParticipantStore store) {
        return new FastParticipantService(store);
    }

    @Bean
    BillerStore billerStore(JdbcClient jdbc) {
        return new JdbcBillerStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    com.horus.bap.payments.application.port.out.CoreBillers coreBillers(BillerProperties billers, PaymentsV2Properties v2,
            com.horus.bap.commons.web.ServiceTokenProvider aclTokenProvider, ProxyLookupProperties lookups) {
        if (!billers.processorDirectory()) {
            return com.horus.bap.payments.application.port.out.CoreBillers.NONE;
        }
        return new com.horus.bap.payments.adapter.out.acl.RestCoreBillers(org.springframework.web.client.RestClient.builder(),
            v2.core().url(), v2.core().connectTimeout(), v2.core().readTimeout(), aclTokenProvider, lookups.onUsBankCodes());
    }

    @Bean
    @ConditionalOnMissingBean
    com.horus.bap.payments.application.port.out.BillerDirectory billerDirectory(BillerStore store,
            com.horus.bap.payments.application.port.out.CoreBillers processor, BillerProperties billers, Clock clock) {
        return new com.horus.bap.payments.application.service.ProcessorAwareBillerDirectory(store, processor, billers.processorCacheTtl(), clock);
    }

    @Bean
    @ConditionalOnMissingBean
    com.horus.bap.payments.application.port.out.BillReferenceProtector billReferenceProtector(BillReferenceProperties properties) {
        return new com.horus.bap.payments.adapter.out.crypto.AesGcmBillReferenceProtector(properties.key());
    }

    @Bean
    BillerUseCase billerUseCase(com.horus.bap.payments.application.port.out.BillerDirectory directory,
            com.horus.bap.payments.application.port.out.CoreBillers processor, ProxyLookupBudget budget, BillerProperties billers,
            Clock clock) {
        return new BillerService(directory, processor, budget, billers.figures().maxReads(), billers.figures().window(), clock);
    }

    @Bean
    TransactionTemplate transactionTemplate(PlatformTransactionManager tm) {
        return new TransactionTemplate(tm);
    }

    @Bean
    Idempotency idempotency(JdbcClient jdbc) {
        return new Idempotency(jdbc, "pay_idempotency");
    }

    @Bean
    IdempotentExecutor idempotentExecutor(Idempotency idempotency, TransactionTemplate tx, ObjectMapper json) {
        return new IdempotentExecutor(idempotency, tx, json);
    }
}
