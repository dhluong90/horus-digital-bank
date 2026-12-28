package com.horus.bap.paymentprocess.config;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymentprocess.adapter.in.kafka.OrderEventConsumer;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.adapter.in.process.SubprocessProcessSteps;
import com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties;
import com.horus.bap.paymentprocess.adapter.out.http.RestAccountDirectory;
import com.horus.bap.paymentprocess.adapter.out.http.RestAccountFactsGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestCustomerGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestOrdersV2Gateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestPaymentsGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestScreeningGateway;
import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcCaseStore;
import com.horus.bap.paymentprocess.adapter.out.process.EngineMessageCorrelator;
import com.horus.bap.paymentprocess.adapter.out.process.EngineProcessLauncher;
import com.horus.bap.paymentprocess.adapter.out.process.StageToggleProperties;
import com.horus.bap.paymentprocess.adapter.out.rules.EngineLimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.application.port.in.NotifySteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.RepairStubSteps;
import com.horus.bap.paymentprocess.application.port.in.StepUpSteps;
import com.horus.bap.paymentprocess.application.port.in.StepUpTokens;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import com.horus.bap.paymentprocess.application.service.AccountValidationService;
import com.horus.bap.paymentprocess.application.service.ConfirmMessages;
import com.horus.bap.paymentprocess.application.service.EligibilityService;
import com.horus.bap.paymentprocess.application.service.NotifyService;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import com.horus.bap.paymentprocess.application.service.OrderV2StepsService;
import com.horus.bap.paymentprocess.application.service.PaymentService;
import com.horus.bap.paymentprocess.application.service.RepairStubService;
import com.horus.bap.paymentprocess.application.service.StepUpStepsService;
import com.horus.bap.paymentprocess.application.service.StepUpTokenService;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import io.github.dhluong90.bpm.process.api.MessageService;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import io.github.dhluong90.bpm.rules.api.DecisionLogService;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** Wires the application to its adapters. The engines' own beans come from their starters. */
@Configuration
@EnableConfigurationProperties({
    AlertNotifyProperties.class,
    BillReferenceProperties.class,
    CreditorBindingProperties.class,
    DownstreamProperties.class,
    HubWaitProperties.class,
    StepUpWaitProperties.class,
    LimitProperties.class,
    OrderEventsProperties.class,
    PaymentTypeProperties.class,
    StageToggleProperties.class,
    com.horus.bap.paymentprocess.adapter.out.process.OverseasLimitProperties.class,
    StartTokenProperties.class,
    NewDeviceProperties.class,
    OwnBankProperties.class,
    ScreeningExemptionProperties.class,
    RuleDecisionProperties.class
})
class PaymentProcessConfig {

    /**
     * The clock of this service and of both embedded engines, which take the host's {@link Clock} bean. It ticks in
     * microseconds, the precision PostgreSQL stores. With the system clock's nanoseconds (Linux), an instant in the
     * last half microsecond of a millisecond is rounded up into the next millisecond when stored, so a Rule Engine
     * decision whose ULID carries the earlier millisecond is never found by id; the payment step reading it back then
     * fails on every retry and the payment stops in an incident (#291).
     */
    @Bean
    Clock clock() {
        return storablePrecision(Clock.systemUTC());
    }

    /** A clock reading {@code source} truncated to whole microseconds, so every instant is stored exactly as read. */
    static Clock storablePrecision(Clock source) {
        return Clock.tick(source, Duration.ofNanos(1_000));
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.BillReferences billReferences(CaseStore cases) {
        return (tenantId, paymentId) -> cases.find(tenantId, paymentId).map(PaymentCase::billReference);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher billReferenceCipher(BillReferenceProperties properties) {
        return new com.horus.bap.paymentprocess.adapter.out.crypto.AesGcmBillReferenceCipher(properties.key());
    }

    @Bean
    CaseStore caseStore(JdbcClient jdbc, ObjectMapper json, com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher cipher) {
        return new JdbcCaseStore(jdbc, json, cipher);
    }

    @Bean
    ServiceTokenProvider serviceTokenProvider(DownstreamProperties props, Clock clock, Environment env) {
        return new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), clock,
                ServiceTokenLimits.from(env));
    }

    @Bean
    PaymentsGateway paymentsGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestPaymentsGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    AccountFactsGateway accountFactsGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestAccountFactsGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    AccountDirectory accountDirectory(AccountFactsGateway accountFacts) {
        return new RestAccountDirectory(accountFacts);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway screeningExemptionGateway(DownstreamProperties props,
                                                                                                         ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentprocess.adapter.out.http.RestScreeningExemptionGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    CustomerGateway customerGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestCustomerGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.DeviceGateway deviceGateway(NewDeviceProperties device, DownstreamProperties props,
                                                                                  ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentprocess.adapter.out.http.RestDeviceGateway(RestClient.builder(), device.iamUrl(), props, tokens);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps coolingOffSteps(
            com.horus.bap.paymentprocess.application.port.out.DeviceGateway devices, CaseStore cases, PaymentTypeProperties types,
            Clock clock, NewDeviceProperties device) {
        return new com.horus.bap.paymentprocess.application.service.CoolingOffService(devices, cases, types.catalog(), clock,
                device.enabled(), device.coolingOffHours(), com.horus.bap.commons.money.Money.ofMinor(device.currency(), device.maxTotalMinor()));
    }

    @Bean
    ServiceTaskHandler coolingOffFactsStep(com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps steps) {
        return PaymentProcessSteps.coolingOffFacts(steps);
    }

    @Bean
    ServiceTaskHandler recordOpensAtStep(com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps steps) {
        return PaymentProcessSteps.recordOpensAt(steps);
    }

    @Bean
    ScreeningPort screeningPort(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestScreeningGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    EligibilitySteps eligibilitySteps(CustomerGateway customers, LimitDecisionLookup decisions) {
        return new EligibilityService(customers, decisions);
    }

    @Bean
    AccountValidationSteps accountValidationSteps(AccountFactsGateway accountFacts, CustomerGateway customers,
                                                  PaymentsGateway payments, LimitDecisionLookup decisions,
                                                  com.horus.bap.paymentprocess.application.service.PayeeNames names, OwnBankProperties ownBank) {
        return new AccountValidationService(accountFacts, customers, payments, decisions, names, ownBank.mainCode());
    }

    @Bean
    NotifySteps notifySteps(CustomerGateway customers, LimitDecisionLookup decisions) {
        return new NotifyService(customers, decisions);
    }

    @Bean
    RepairStubSteps repairStubSteps(CaseStore cases) {
        return new RepairStubService(cases);
    }

    @Bean
    ProcessLauncher processLauncher(@Lazy ProcessEngine engine, StageToggleProperties stages, PaymentTypeProperties types,
                                    CustomerGateway customers, PaymentsGateway payments,
                                    com.horus.bap.paymentprocess.adapter.out.process.OverseasLimitProperties overseasLimits) {
        return new EngineProcessLauncher(engine, stages, types.catalog(), EngineProcessLauncher.payeeNewness(customers, payments),
                overseasLimits);
    }

    @Bean
    ProcessMessageCorrelator processMessageCorrelator(@Lazy MessageService messages) {
        return new EngineMessageCorrelator(messages);
    }

    @Bean
    OrderEventCorrelator orderEventCorrelator(
            ProcessMessageCorrelator correlator, ObjectMapper json, OrderEventsProperties props) {
        return new OrderEventCorrelator(correlator, json, props.retryBackoffs(), d -> Thread.sleep(d.toMillis()));
    }

    @Bean
    @ConditionalOnProperty(prefix = "payment-process.events", name = "consumer-enabled", havingValue = "true")
    OrderEventConsumer orderEventConsumer(OrderEventCorrelator correlator) {
        return new OrderEventConsumer(correlator);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.AlertNotices alertNotices(JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcAlertNotices(jdbc, clock);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters alertDeadLetters(JdbcClient jdbc, Clock clock,
            io.micrometer.core.instrument.MeterRegistry metrics) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcAlertDeadLetters(jdbc, clock, metrics);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.AlertNotifier alertNotifier(CustomerGateway customers,
            com.horus.bap.paymentprocess.application.port.out.AlertNotices notices, ObjectMapper json, AlertNotifyProperties props,
            com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters deadLetters) {
        var routes = new java.util.HashMap<String, com.horus.bap.paymentprocess.application.service.AlertNotifier.Route>();
        props.kinds().forEach((kind, r) -> routes.put(kind,
                new com.horus.bap.paymentprocess.application.service.AlertNotifier.Route(r.enabled(), r.channel(), r.template(), r.text())));
        return new com.horus.bap.paymentprocess.application.service.AlertNotifier(customers, notices, json, routes, deadLetters,
                props.retryBackoffs(), d -> Thread.sleep(d.toMillis()));
    }

    @Bean
    @ConditionalOnProperty(prefix = "payment-process.events", name = "consumer-enabled", havingValue = "true")
    com.horus.bap.paymentprocess.adapter.in.kafka.AlertEventConsumer alertEventConsumer(
            com.horus.bap.paymentprocess.application.service.AlertNotifier notifier) {
        return new com.horus.bap.paymentprocess.adapter.in.kafka.AlertEventConsumer(notifier);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.StandingInstructions standingInstructions(DownstreamProperties props,
                                                                                               ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentprocess.adapter.out.http.RestStandingInstructions(RestClient.builder(), props, tokens);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts occurrenceStarts(JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcOccurrenceStarts(jdbc, clock);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.OccurrenceStarter occurrenceStarter(
            com.horus.bap.paymentprocess.application.port.out.StandingInstructions instructions,
            com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts starts, PaymentUseCase payments, ObjectMapper json,
            OrderEventsProperties props, PlatformTransactionManager tm, io.micrometer.core.instrument.MeterRegistry metrics) {
        TransactionTemplate tx = new TransactionTemplate(tm);
        return new com.horus.bap.paymentprocess.application.service.OccurrenceStarter(instructions, starts, payments,
                occurrenceLaunch(payments, tx), json, props.occurrenceLimitChannel(), props.occurrenceClaimLease(),
                reason -> metrics.counter("payment.plan_occurrences.missed", "reason", reason).increment());
    }

    /** What other services know is read before the transaction, so no connection waits for them; only the start is inside it. */
    static com.horus.bap.paymentprocess.application.service.OccurrenceStarter.Launch occurrenceLaunch(
            PaymentUseCase payments, org.springframework.transaction.support.TransactionOperations tx) {
        return command -> {
            PaymentUseCase.Prepared prepared = payments.prepare(command);
            return tx.execute(s -> payments.start(prepared));
        };
    }

    @Bean
    com.horus.bap.paymentprocess.adapter.in.scheduling.UnstartedOccurrencesGauge unstartedOccurrencesGauge(
            com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts starts, io.micrometer.core.instrument.MeterRegistry registry) {
        return new com.horus.bap.paymentprocess.adapter.in.scheduling.UnstartedOccurrencesGauge(starts, registry);
    }

    @Bean
    @ConditionalOnProperty(prefix = "payment-process.events", name = "consumer-enabled", havingValue = "true")
    com.horus.bap.paymentprocess.adapter.in.kafka.StandingInstructionEventConsumer standingInstructionEventConsumer(
            com.horus.bap.paymentprocess.application.service.OccurrenceStarter starter) {
        return new com.horus.bap.paymentprocess.adapter.in.kafka.StandingInstructionEventConsumer(starter);
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    @ConditionalOnProperty(prefix = "payment-process.events", name = "consumer-enabled", havingValue = "true")
    com.horus.bap.paymentprocess.adapter.in.scheduling.OccurrenceSweep occurrenceSweep(
            com.horus.bap.paymentprocess.application.service.OccurrenceStarter starter, OrderEventsProperties props,
            com.horus.bap.paymentprocess.adapter.in.scheduling.UnstartedOccurrencesGauge gauge) {
        return new com.horus.bap.paymentprocess.adapter.in.scheduling.OccurrenceSweep(starter, props.occurrenceSweepInterval(), gauge);
    }

    @Bean
    EngineLimitDecisionLookup engineDecisionLookup(DecisionLogService log, io.github.dhluong90.bpm.rules.api.VersionService versions) {
        return new EngineLimitDecisionLookup(log, versions);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox ruleDecisionOutbox(JdbcClient jdbc) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcRuleDecisionOutbox(jdbc);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink ruleDecisionSink(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentprocess.adapter.out.http.RestRuleDecisionSink(RestClient.builder(), props, tokens);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.RuleDecisionReporter ruleDecisionReporter(
            com.horus.bap.paymentprocess.application.port.out.LoggedDecisionLookup log,
            com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox outbox, Clock clock) {
        return new com.horus.bap.paymentprocess.application.service.RuleDecisionReporter(log, outbox, clock);
    }

    @Bean
    ServiceTaskHandler reportRuleDecisionStep(com.horus.bap.paymentprocess.application.port.in.RuleDecisionSteps steps) {
        return PaymentProcessSteps.reportRuleDecision(steps);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.RuleDecisionRelay ruleDecisionRelay(
            com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox outbox,
            com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink sink, Clock clock, RuleDecisionProperties props, DownstreamProperties downstream) {
        Duration lease = props.effectiveLease(downstream.connectTimeout().plus(downstream.readTimeout()));
        return new com.horus.bap.paymentprocess.application.service.RuleDecisionRelay(outbox, sink, clock, lease, props.maxAttempts(),
                props.initialBackoff(), props.maxBackoff());
    }

    @Bean
    com.horus.bap.paymentprocess.adapter.in.scheduling.RuleDecisionDeadGauge ruleDecisionDeadGauge(
            com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox outbox, io.micrometer.core.instrument.MeterRegistry registry) {
        return new com.horus.bap.paymentprocess.adapter.in.scheduling.RuleDecisionDeadGauge(outbox, registry);
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    @ConditionalOnProperty(prefix = "payment-process.rule-decisions", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
    com.horus.bap.paymentprocess.adapter.in.scheduling.RuleDecisionSweep ruleDecisionSweep(
            com.horus.bap.paymentprocess.application.service.RuleDecisionRelay relay, RuleDecisionProperties props,
            com.horus.bap.paymentprocess.adapter.in.scheduling.RuleDecisionDeadGauge deadGauge) {
        return new com.horus.bap.paymentprocess.adapter.in.scheduling.RuleDecisionSweep(relay, props.sweepInterval(), props.batchSize(), deadGauge);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseasCreditors(CaseStore cases, ObjectMapper json) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JsonOverseasCreditors(cases, json);
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
    com.horus.bap.commons.binding.CreditorKeys creditorKeys(CreditorBindingProperties properties) {
        return properties.keysFile() == null || properties.keysFile().isBlank() ? com.horus.bap.commons.binding.CreditorKeys.none()
                : new com.horus.bap.commons.binding.FileCreditorKeys(java.nio.file.Path.of(properties.keysFile()));
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
    com.horus.bap.paymentprocess.application.port.out.CreditorBinder creditorBinder(com.horus.bap.commons.binding.CreditorKeys keys) {
        return new com.horus.bap.paymentprocess.adapter.out.binding.KeyedCreditorBinder(keys);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.StartedRequests startedRequests(JdbcClient jdbc, ObjectMapper json) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcStartedRequests(jdbc, json);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.in.RequestKeyReads requestKeyReads(
            com.horus.bap.paymentprocess.application.port.out.StartedRequests requests) {
        return new com.horus.bap.paymentprocess.application.service.RequestKeyReadService(requests);
    }

    @Bean
    PaymentService paymentService(CaseStore cases, ProcessLauncher launcher, AccountDirectory accounts, LimitDecisionLookup decisions,
                                  Clock clock, LimitProperties limit, PaymentTypeProperties types,
                                  com.horus.bap.paymentprocess.application.port.out.QrPayloadVault qrVault,
                                  @org.springframework.beans.factory.annotation.Value("${horus.payment-process.qr-payload-ttl:PT1H}")
                                  java.time.Duration qrPayloadTtl,
                                  com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseas,
                                  com.horus.bap.paymentprocess.application.port.out.CreditorBinder binder,
                                  com.horus.bap.paymentprocess.application.service.PayeeNames names) {
        return new PaymentService(cases, launcher, accounts, decisions, () -> Ulid.prefixed("pmt"), clock, limit.zone(),
                types.catalog(), qrVault, qrPayloadTtl, overseas, binder, names);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.PayeeNames payeeNames(com.horus.bap.paymentprocess.application.port.out.PaymentsGateway payments,
                                  com.horus.bap.paymentprocess.application.port.out.CustomerGateway customers, OwnBankProperties ownBank, Clock clock) {
        return new com.horus.bap.paymentprocess.application.service.PayeeNames(payments, customers, ownBank.bankCodes(), clock);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.QrPayloadVault qrPayloadVault(JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcQrPayloadVault(jdbc, clock);
    }

    @Bean
    OrdersV2Gateway ordersV2Gateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestOrdersV2Gateway(RestClient.builder(), props, tokens);
    }

    @Bean
    OrderV2Steps orderV2Steps(OrdersV2Gateway orders, CustomerGateway customers, HubWaitProperties wait, Clock clock, CaseStore cases) {
        return new OrderV2StepsService(orders, customers, wait::policyFor, clock, cases);
    }

    @Bean
    StepUpSteps stepUpSteps(OrdersV2Gateway orders, StepUpWaitProperties wait, Clock clock, StepUpTokenVault vault,
                            StepUpRequirements requirements,
                            com.horus.bap.paymentprocess.application.service.NameCheckValidity nameCheck) {
        return new StepUpStepsService(orders, wait::windowFor, clock, wait.maxRefusedSigns(), vault, requirements, nameCheck,
                wait.sendMargin());
    }

    @Bean
    StepUpTokens stepUpTokens(CaseStore cases, OrdersV2Gateway orders, ProcessMessageCorrelator correlator,
                              StepUpWaitProperties stepUp, StepUpTokenVault vault, Clock clock, StepUpRequirements requirements,
                              com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps devices) {
        return new StepUpTokenService(cases, orders, correlator, stepUp.tokenPrefix(), vault, clock, StepUpWaitProperties.MAX, requirements,
                stepUp.notConfirmedListedFor(), devices, stepUp::windowFor);
    }

    @Bean
    StepUpRequirements stepUpRequirements(JdbcClient jdbc, Clock clock, StepUpWaitProperties stepUp) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcStepUpRequirements(jdbc, clock, stepUp.requirementRetention());
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.out.StartTokenRegister startTokenRegister(JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcStartTokenRegister(jdbc, clock);
    }

    @Bean
    com.horus.bap.paymentprocess.application.service.StartTokenPolicy startTokenPolicy(
            com.horus.bap.paymentprocess.application.port.out.StartTokenRegister register, StartTokenProperties props) {
        return new com.horus.bap.paymentprocess.application.service.StartTokenPolicy(register,
                java.util.Set.copyOf(props.allowedAzp()), props.maxLifetime(), props.retentionSkew());
    }

    @Bean
    StepUpTokenVault stepUpTokenVault(JdbcClient jdbc, Clock clock) {
        return new com.horus.bap.paymentprocess.adapter.out.persistence.JdbcStepUpTokenVault(jdbc, clock);
    }

    @Bean
    ServiceAdapter requestAuthorisationStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.requestAuthorisation(steps);
    }

    @Bean
    ConfirmMessages confirmMessages(CustomerGateway customers, StepUpWaitProperties stepUp) {
        var m = stepUp.messages();
        return new ConfirmMessages(customers, Map.of(
                ConfirmMessages.Kind.WAITING, new ConfirmMessages.Message(m.waiting().channel(), m.waiting().template(), m.waiting().text()),
                ConfirmMessages.Kind.NOT_CONFIRMED,
                new ConfirmMessages.Message(m.notConfirmed().channel(), m.notConfirmed().template(), m.notConfirmed().text())),
                m.retryBackoffs(), Thread::sleep);
    }

    @Bean
    ServiceAdapter tellConfirmationStep(ConfirmMessages messages) {
        return OrderV2ProcessSteps.tellCustomer(messages);
    }

    @Bean
    ServiceAdapter signOrderStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.signOrder(steps);
    }

    @Bean
    ServiceAdapter expireOrderStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.expireOrder(steps);
    }

    @Bean
    ServiceTaskHandler stepUpNotNeededAheadStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.notNeededAhead(steps);
    }

    @Bean
    ServiceTaskHandler stepUpDueStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.stepUpDue(steps);
    }

    @Bean
    ServiceTaskHandler stepUpRefusedStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.stepUpRefused(steps);
    }

    @Bean
    ServiceTaskHandler clearStepUpTokenStep(StepUpSteps steps) {
        return OrderV2ProcessSteps.clearStepUpToken(steps);
    }

    @Bean
    ServiceAdapter createOrderV2Step(OrderV2Steps steps, com.horus.bap.paymentprocess.application.port.out.QrPayloadVault qrVault,
                                     com.horus.bap.paymentprocess.application.port.out.BillReferences billReferences,
                                     com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseas) {
        return OrderV2ProcessSteps.create(steps, qrVault, billReferences, overseas);
    }

    @Bean
    ServiceAdapter readOrderStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.readOrder(steps);
    }

    @Bean
    ServiceAdapter validateOrderStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.validate(steps);
    }

    @Bean
    ServiceAdapter rejectOrderV2Step(OrderV2Steps steps) {
        return OrderV2ProcessSteps.reject(steps);
    }

    @Bean
    ServiceAdapter holdOrderForReviewStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.holdForReview(steps);
    }

    @Bean
    ServiceAdapter blockOrderV2Step(OrderV2Steps steps) {
        return OrderV2ProcessSteps.block(steps);
    }

    @Bean
    com.horus.bap.paymentprocess.application.port.in.ScreeningSteps screeningSteps(ScreeningPort screening, AccountFactsGateway accountFacts, CustomerGateway customers,
                                                                                com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway exemptionAudit,
                                                                                ScreeningExemptionProperties exemption, Clock clock,
                                                                                com.horus.bap.paymentprocess.application.port.out.PaymentsGateway payments) {
        return new com.horus.bap.paymentprocess.application.service.ScreeningService(screening, accountFacts, customers, exemptionAudit, exemption.ownAccountProducts(),
                exemption.paymentTypes(), payments, clock);
    }

    @Bean
    ServiceTaskHandler screenStep(com.horus.bap.paymentprocess.application.port.in.ScreeningSteps steps) {
        return PaymentProcessSteps.screen(steps);
    }

    @Bean
    ServiceAdapter reserveLimitStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.reserveLimit(steps);
    }

    @Bean
    ServiceAdapter limitPositionStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.limitPosition(steps);
    }

    @Bean
    ServiceAdapter releaseLimitStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.releaseLimit(steps);
    }

    @Bean
    ServiceAdapter authoriseOrderStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.authorise(steps);
    }

    @Bean
    ServiceAdapter submitToHubStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.submitToHub(steps);
    }

    @Bean
    ServiceAdapter hubCheckStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.hubCheck(steps);
    }

    @Bean
    ServiceTaskHandler hubWaitStartStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.hubWaitStart(steps);
    }

    @Bean
    ServiceTaskHandler hubTickDueStep(OrderV2Steps steps) {
        return OrderV2ProcessSteps.hubTickDue(steps);
    }

    @Bean
    ServiceTaskHandler echoStep() {
        return OrderV2ProcessSteps.echo();
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "prc_idempotency"), new TransactionTemplate(tm), json);
    }

    @Bean
    ServiceTaskHandler recordLimitStep(PaymentSteps steps) {
        return PaymentProcessSteps.recordLimit(steps);
    }

    @Bean
    ServiceTaskHandler recordLimitRefusalStep(PaymentSteps steps) {
        return PaymentProcessSteps.recordLimitRefusal(steps);
    }

    @Bean
    ServiceTaskHandler finishStep(PaymentSteps steps) {
        return PaymentProcessSteps.finish(steps);
    }

    @Bean
    ServiceTaskHandler buildReservationsStep() {
        return PaymentProcessSteps.buildReservations();
    }

    @Bean
    ServiceTaskHandler refuseCreateStep() {
        return PaymentProcessSteps.refuseCreate();
    }

    @Bean
    ServiceTaskHandler resolvePayeeNameStep() {
        return PaymentProcessSteps.resolvePayeeName();
    }

    @Bean
    ServiceTaskHandler skippedStep() {
        return SubprocessProcessSteps.skipped();
    }

    @Bean
    ServiceAdapter customerPartyFactsStep(EligibilitySteps steps) {
        return SubprocessProcessSteps.partyFacts(steps);
    }

    @Bean
    ServiceTaskHandler eligibilityBuildResultStep(EligibilitySteps steps) {
        return SubprocessProcessSteps.eligibilityResult(steps);
    }

    @Bean
    ServiceAdapter debitAccountFactsStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.debitAccountFacts(steps);
    }

    @Bean
    ServiceAdapter creditAccountFactsStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.creditAccountFacts(steps);
    }

    @Bean
    ServiceAdapter accountRelationshipStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.accountRelationship(steps);
    }

    @Bean
    ServiceTaskHandler validationCheckDebitHardRulesStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.checkDebitHardRules(steps);
    }

    @Bean
    ServiceTaskHandler validationBuildResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationResult(steps);
    }

    @Bean
    ServiceAdapter confirmProxyLookupStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.confirmProxyLookup(steps);
    }

    @Bean
    ServiceAdapter fastParticipantStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.fastParticipant(steps);
    }

    @Bean
    ServiceAdapter billerStep(AccountValidationSteps steps, com.horus.bap.paymentprocess.application.port.out.BillReferences billReferences) {
        return SubprocessProcessSteps.biller(steps, billReferences);
    }

    @Bean
    ServiceTaskHandler validationProxyResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationProxyResult(steps);
    }

    @Bean
    ServiceTaskHandler validationOverseasResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationOverseasResult(steps);
    }

    @Bean
    ServiceTaskHandler validationFastResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationFastResult(steps);
    }

    @Bean
    ServiceTaskHandler validationBillerResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationBillerResult(steps);
    }

    @Bean
    ServiceTaskHandler validationRecheckResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationRecheckResult(steps);
    }

    @Bean
    ServiceAdapter customerSendAlertStep(NotifySteps steps) {
        return SubprocessProcessSteps.sendAlert(steps);
    }

    @Bean
    ServiceTaskHandler notifyBuildResultStep(NotifySteps steps) {
        return SubprocessProcessSteps.notifyResult(steps);
    }

    @Bean
    ServiceTaskHandler repairStubStep(RepairStubSteps steps) {
        return SubprocessProcessSteps.repairStub(steps);
    }
}
