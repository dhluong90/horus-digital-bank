package com.horus.bap.payments.config;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.adapter.in.scheduler.HoldReleaseJob;
import com.horus.bap.payments.adapter.out.acl.RestCoreAccounts;
import com.horus.bap.payments.adapter.out.acl.RestCoreHolds;
import com.horus.bap.payments.adapter.out.acl.RestCustomerDirectory;
import com.horus.bap.payments.adapter.out.acl.RestPaymentHub;
import com.horus.bap.payments.adapter.out.acl.RestProxyRegistry;
import com.horus.bap.payments.adapter.out.outbox.OutboxProxyRegistrationEvents;
import com.horus.bap.payments.adapter.out.persistence.JdbcProxyRegistrationStore;
import com.horus.bap.payments.application.port.in.ProxyRegistrationUseCase;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import com.horus.bap.payments.application.port.out.ProxyRegistrationEvents;
import com.horus.bap.payments.application.port.out.ProxyRegistrationStore;
import com.horus.bap.payments.application.port.out.ProxyRegistry;
import com.horus.bap.payments.application.service.ProxyRegistrationService;
import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.adapter.out.iam.RestCustomerStepUp;
import com.horus.bap.payments.adapter.out.persistence.JdbcOrderV2Store;
import com.horus.bap.payments.application.port.in.AccountBalancesUseCase;
import com.horus.bap.payments.application.port.in.AccountFactsUseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OwnBankNameUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.PayeeRegistry;
import com.horus.bap.payments.adapter.out.customer.RestPayeeRegistry;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.AccountBalancesService;
import com.horus.bap.payments.application.service.AccountFactsService;
import com.horus.bap.payments.application.service.OwnBankNamePolicy;
import com.horus.bap.payments.application.service.OwnBankNameService;
import com.horus.bap.payments.application.service.OrderLimits;
import com.horus.bap.payments.application.service.OrderV2Policy;
import com.horus.bap.payments.application.service.OrderV2Service;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** Payment Order v2 (#274): the order store, the ACL clients, the hub event inbox and the hold releaser. */
@Configuration
@EnableConfigurationProperties({PaymentsV2Properties.class, KillSwitchProperties.class, BlockProperties.class})
class PaymentsV2Config {

    @Bean
    OrderV2Store orderV2Store(JdbcClient jdbc, ObjectMapper json) {
        return new JdbcOrderV2Store(jdbc, json);
    }

    @Bean
    Transactions transactions(TransactionTemplate tx) {
        return new Transactions() {
            @Override
            public <T> T inTransaction(java.util.function.Supplier<T> work) {
                return tx.execute(status -> work.get());
            }
        };
    }

    @Bean
    OrderV2Policy orderV2Policy(PaymentsV2Properties p, KillSwitchProperties switches) {
        Map<String, String> levels = p.paymentTypes().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().serviceLevel()));
        var inactive = p.paymentTypes().entrySet().stream().filter(e -> !e.getValue().active()
                || switches.notSent().contains(e.getKey())).map(Map.Entry::getKey) // no switch can stop a type that is not sent, so none is accepted (#650)
                .collect(Collectors.toSet());
        var nameCheck = p.paymentTypes().entrySet().stream().filter(e -> e.getValue().nameCheckRequired()).map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        Map<String, Money> floors = p.paymentTypes().entrySet().stream().filter(e -> e.getValue().signatureFloor() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().signatureFloor()));
        Map<String, java.util.Set<String>> kinds = p.paymentTypes().entrySet().stream().filter(e -> e.getValue().proxyMethods() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, e -> java.util.Set.copyOf(e.getValue().proxyMethods())));
        LoggerFactory.getLogger(PaymentsV2Config.class).info("payments.v2 effective signature-required-from floors: {}",
                new java.util.TreeMap<>(floors));
        return new OrderV2Policy(levels, inactive, p.validUntil(), p.defaultValidUntil(), p.clockSkewGrace(),
                p.holds().channelHolds(), p.holds().ttl(), p.holds().releaseLease(), nameCheck, floors, kinds);
    }

    /**
     * The token of client payments-svc for the two ACLs: the realm's default scopes only, which carry neither
     * {@code svc:on-behalf} nor {@code svc:iam.step-up.consume}, so an ACL cannot replay it to iam or name a customer.
     */
    @Bean
    ServiceTokenProvider aclTokenProvider(PaymentsV2Properties p, Clock clock, Environment env) {
        return new ServiceTokenProvider(p.serviceAuth().tokenUri(), p.serviceAuth().clientId(), p.serviceAuth().clientSecret(),
                RestClient.builder(), clock, ServiceTokenLimits.from(env));
    }

    /** The token for iam alone (audience iam): it may spend a customer's step-up and name the customer. Never sent to an ACL. */
    @Bean
    ServiceTokenProvider iamTokenProvider(PaymentsV2Properties p, Clock clock, Environment env) {
        return new ServiceTokenProvider(p.serviceAuth().tokenUri(), p.serviceAuth().clientId(), p.serviceAuth().clientSecret(),
                p.serviceAuth().iamScope(), RestClient.builder(), clock, ServiceTokenLimits.from(env));
    }

    /** The token for the customer service alone (audience customer): reads and writes as a named customer. Never sent to an ACL. */
    @Bean
    ServiceTokenProvider customerTokenProvider(PaymentsV2Properties p, Clock clock, Environment env) {
        return new ServiceTokenProvider(p.serviceAuth().tokenUri(), p.serviceAuth().clientId(), p.serviceAuth().clientSecret(),
                p.serviceAuth().customerScope(), RestClient.builder(), clock, ServiceTokenLimits.from(env));
    }

    @Bean
    @ConditionalOnMissingBean
    PaymentHub paymentHub(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, ObjectMapper json, CoreAccounts accounts,
                          com.horus.bap.payments.application.port.out.CoreLiens liens) {
        return new com.horus.bap.payments.adapter.out.acl.LienAwarePaymentHub(
                new RestPaymentHub(RestClient.builder(), p.hub().url(), p.hub().connectTimeout(), p.hub().readTimeout(),
                        aclTokenProvider, json),
                accounts, liens);
    }

    @Bean
    @ConditionalOnMissingBean
    CoreHolds coreHolds(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, CoreAccounts accounts,
                        com.horus.bap.payments.application.port.out.CoreLiens liens) {
        return new com.horus.bap.payments.adapter.out.acl.LienAwareCoreHolds(
                new RestCoreHolds(RestClient.builder(), p.core().url(), p.core().connectTimeout(), p.core().readTimeout(), aclTokenProvider),
                accounts, liens);
    }

    @Bean
    @ConditionalOnMissingBean
    CoreAccounts coreAccounts(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, Clock clock) {
        return new RestCoreAccounts(RestClient.builder(), p.core().url(), p.core().connectTimeout(), p.core().readTimeout(),
                aclTokenProvider, clock);
    }

    /**
     * The bounded pool the balances query reads the core on; its size caps the core reads in flight on this replica. Held in
     * its own type, not as an {@code Executor} bean, so Spring Boot's application task executor stays in place.
     */
    record BalanceReads(ExecutorService pool) implements AutoCloseable {
        @Override
        public void close() {
            pool.shutdownNow();
        }
    }

    @Bean
    @ConditionalOnMissingBean
    CustomerStepUp customerStepUp(PaymentsV2Properties p, @org.springframework.beans.factory.annotation.Qualifier("iamTokenProvider")
                                  ServiceTokenProvider iamTokenProvider, ObjectMapper json) {
        return new RestCustomerStepUp(RestClient.builder(), p.iam().url(), p.iam().connectTimeout(), p.iam().readTimeout(),
                iamTokenProvider, json);
    }

    @Bean
    @ConditionalOnMissingBean
    ProxyRegistry proxyRegistry(PaymentsV2Properties p, ServiceTokenProvider aclTokenProvider, ObjectMapper json) {
        return new RestProxyRegistry(RestClient.builder(), p.hub().url(), p.hub().connectTimeout(), p.hub().readTimeout(),
                aclTokenProvider, json);
    }

    @Bean
    @ConditionalOnMissingBean
    CustomerDirectory customerDirectory(PaymentsV2Properties p, @org.springframework.beans.factory.annotation.Qualifier("customerTokenProvider")
                                        ServiceTokenProvider customerTokenProvider) {
        return new RestCustomerDirectory(RestClient.builder(), p.customer().url(), p.customer().connectTimeout(),
                p.customer().readTimeout(), customerTokenProvider);
    }

    @Bean
    ProxyRegistrationStore proxyRegistrationStore(JdbcClient jdbc) {
        return new JdbcProxyRegistrationStore(jdbc);
    }

    @Bean
    ProxyRegistrationEvents proxyRegistrationEvents(Outbox outbox) {
        return new OutboxProxyRegistrationEvents(outbox);
    }

    @Bean
    ProxyRegistrationUseCase proxyRegistrationUseCase(ProxyRegistrationStore store, ProxyRegistry registry, CustomerDirectory customers,
                                                      CoreAccounts accounts, CustomerStepUp stepUp, ProxyRegistrationEvents events,
                                                      Transactions tx, Clock clock, PaymentsV2Properties p) {
        return new ProxyRegistrationService(store, registry, customers, accounts, stepUp, events, tx, clock,
                p.stepUp().proxyRegisterAction());
    }

    @Bean
    @ConditionalOnMissingBean
    PayeeRegistry payeeRegistry(PaymentsV2Properties p, @org.springframework.beans.factory.annotation.Qualifier("customerTokenProvider")
                                ServiceTokenProvider customerTokenProvider) {
        return new RestPayeeRegistry(RestClient.builder(), p.customer().url(), p.customer().connectTimeout(), p.customer().readTimeout(),
                customerTokenProvider);
    }

    @Bean
    BalanceReads balanceReads(PaymentsV2Properties p) {
        return new BalanceReads(Executors.newFixedThreadPool(p.balances().coreConcurrency(),
                Thread.ofPlatform().name("core-balance-read-", 0).daemon(true).factory()));
    }

    @Bean
    AccountBalancesUseCase accountBalancesUseCase(CoreAccounts core, BalanceReads balanceReads, PaymentsV2Properties p) {
        return new AccountBalancesService(core, balanceReads.pool(), p.balances().deadline());
    }

    @Bean
    OwnBankNameUseCase ownBankNameUseCase(CoreAccounts core, ProxyLookupUseCase lookups, OwnBankNameProperties props, JdbcClient jdbc,
                                          ProxyLookupProperties nameChecks, Clock clock) {
        return new OwnBankNameService(core, lookups, new OwnBankNamePolicy(props.payableStatuses(), props.blockingRestrictions()),
                new com.horus.bap.payments.adapter.out.persistence.JdbcOwnBankNameChecks(jdbc), nameChecks.validity(), clock);
    }

    @Bean
    com.horus.bap.payments.application.port.in.PaymentTypesUseCase paymentTypesUseCase(OrderV2Policy policy,
            com.horus.bap.payments.application.port.out.KillSwitchStore switches,
            com.horus.bap.payments.application.service.SwitchTypes types) {
        return new com.horus.bap.payments.application.service.PaymentTypesService(policy, switches, types);
    }

    @Bean
    AccountFactsUseCase accountFactsUseCase(CoreAccounts core) {
        return new AccountFactsService(core);
    }

    private static void sleep(java.time.Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Bean
    com.horus.bap.payments.application.service.NameCheckRenewal nameCheckRenewal(OrderV2Store orders,
            com.horus.bap.payments.application.port.out.ProxyLookupStore lookups, ProxyLookupUseCase budget,
            org.springframework.jdbc.core.simple.JdbcClient jdbc, PaymentHub hub, OrderV2Policy policy, ProxyLookupProperties props,
            PaymentsV2Properties v2, Clock clock, io.micrometer.core.instrument.MeterRegistry meters) {
        props.renewal().requireAnswerInTime(v2.hub().connectTimeout(), v2.hub().readTimeout());
        return new com.horus.bap.payments.application.service.NameCheckRenewal(orders, lookups, budget,
                new com.horus.bap.payments.adapter.out.persistence.JdbcNameCheckRenewalStore(jdbc), hub, policy,
                new com.horus.bap.payments.application.service.NameCheckRenewal.Tries(props.renewal().window(), props.renewal().pause()),
                clock, PaymentsV2Config::sleep,
                refusal -> meters.counter("name_check.renewals", "outcome", refusal == null ? "RENEWED" : "REFUSED", "reason",
                        refusal == null ? "NONE" : refusal.name()).increment());
    }

    @Bean
    OrderV2UseCase orderV2UseCase(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                                  Transactions tx, OrderV2Policy policy, Clock clock, PaymentsProperties props, CustomerStepUp stepUp,
                                  PaymentsV2Properties v2, ProxyLookupUseCase lookups, PayeeRegistry payees,
                                  com.horus.bap.payments.application.port.in.ControlGate gate,
                                  com.horus.bap.payments.application.port.out.BillerDirectory billers,
                                  com.horus.bap.payments.application.port.out.BillReferenceProtector references,
                                  com.horus.bap.payments.application.service.Scheduling scheduling,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.port.in.OrderReturnHooks> returnHooks,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.port.in.OrderRepairHooks> repairHooks,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.port.in.OrderHoldHooks> holdHooks,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.port.in.HeldPaymentTimes> holdTimes,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.service.OverseasOrders> overseas,
                                  org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.service.PlanAlerts> planAlerts,
                                  com.horus.bap.payments.application.service.NameCheckRenewal nameCheckRenewal, CoreAccounts accounts) {
        OrderV2Service service = new OrderV2Service(store, events, hub, holds, limits, tx, policy, clock, ZoneId.of(props.businessZone()), stepUp,
                v2.stepUp().orderSignAction(), lookups, payees, gate, billers, references, scheduling);
        returnHooks.ifAvailable(service::useReturnHooks);
        service.usePlanAlerts(planAlerts::getIfAvailable);
        service.useRepairHooks(repairHooks::getIfAvailable);
        service.useHoldHooks(holdHooks::getIfAvailable, holdTimes::getIfAvailable);
        overseas.ifAvailable(service::useOverseas);
        service.useNameCheckRenewal(nameCheckRenewal);
        service.useAccounts(accounts);
        return service;
    }

    @Bean
    com.horus.bap.payments.application.service.SwitchTypes switchTypes(OrderV2Policy policy, KillSwitchProperties names) {
        return new com.horus.bap.payments.application.service.SwitchTypes(policy.serviceLevels().keySet(), names.aliases(), names.notSent());
    }

    @Bean
    com.horus.bap.payments.application.port.out.KillSwitchStore killSwitchStore(org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        return new com.horus.bap.payments.adapter.out.persistence.JdbcKillSwitchStore(jdbc);
    }

    @Bean
    com.horus.bap.payments.application.port.in.KillSwitchUseCase killSwitchUseCase(
            com.horus.bap.payments.application.port.out.KillSwitchStore store,
            com.horus.bap.payments.application.port.out.ControlStore audit, EventPublisher events, Clock clock,
            com.horus.bap.payments.application.service.SwitchTypes types) {
        return new com.horus.bap.payments.application.service.KillSwitchService(store, audit, events, clock,
                com.horus.bap.commons.web.Ulid::next, types);
    }

    @Bean
    com.horus.bap.payments.application.port.in.ControlGate controlGate(
            com.horus.bap.payments.application.port.out.ControlStore controls,
            com.horus.bap.payments.application.port.out.KillSwitchStore switches,
            com.horus.bap.payments.application.service.SwitchTypes types) {
        return new com.horus.bap.payments.application.service.ControlGateService(controls, switches, types);
    }

    @Bean
    @ConditionalOnProperty(prefix = "payments.v2.hub-events", name = "consumer-enabled", havingValue = "true")
    HubEventConsumer hubEventConsumer(OrderV2UseCase orders, com.horus.bap.payments.application.port.in.HubAdvices advices,
                                      ObjectMapper json,
                                      org.springframework.beans.factory.ObjectProvider<com.horus.bap.payments.application.port.in.OverseasTrackingUseCase> tracking) {
        return new HubEventConsumer(orders, advices, tracking.getIfAvailable(), json);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "payments.v2.holds", name = "pattern", havingValue = "B")
    static class HoldRelease {
        @Bean
        HoldReleaseJob holdReleaseJob(OrderV2UseCase orders, PaymentsV2Properties p) {
            return new HoldReleaseJob(orders, p.holds().releaseBatch());
        }
    }
}
