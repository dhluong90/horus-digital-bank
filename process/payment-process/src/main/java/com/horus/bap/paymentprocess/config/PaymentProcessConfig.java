package com.horus.bap.paymentprocess.config;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymentprocess.adapter.in.kafka.OrderEventConsumer;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.adapter.in.process.SubprocessProcessSteps;
import com.horus.bap.paymentprocess.adapter.out.http.DownstreamProperties;
import com.horus.bap.paymentprocess.adapter.out.http.RestAccountDirectory;
import com.horus.bap.paymentprocess.adapter.out.http.RestCustomerGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestLedgerGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestPaymentsGateway;
import com.horus.bap.paymentprocess.adapter.out.http.RestScreeningGateway;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcCaseStore;
import com.horus.bap.paymentprocess.adapter.out.process.EngineMessageCorrelator;
import com.horus.bap.paymentprocess.adapter.out.process.EngineProcessLauncher;
import com.horus.bap.paymentprocess.adapter.out.process.StageToggleProperties;
import com.horus.bap.paymentprocess.adapter.out.rules.EngineLimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.application.port.in.FundsReservationSteps;
import com.horus.bap.paymentprocess.application.port.in.NotifySteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.in.PostingSteps;
import com.horus.bap.paymentprocess.application.port.in.RailOnUsSteps;
import com.horus.bap.paymentprocess.application.port.in.RepairStubSteps;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.service.AccountValidationService;
import com.horus.bap.paymentprocess.application.service.EligibilityService;
import com.horus.bap.paymentprocess.application.service.FundsReservationService;
import com.horus.bap.paymentprocess.application.service.NotifyService;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import com.horus.bap.paymentprocess.application.service.PostingService;
import com.horus.bap.paymentprocess.application.service.RailOnUsService;
import com.horus.bap.paymentprocess.application.service.RepairStubService;
import com.horus.bap.paymentprocess.application.service.PaymentService;
import io.github.dhluong90.bpm.process.api.MessageService;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import io.github.dhluong90.bpm.rules.api.DecisionLogService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** Wires the application to its adapters. The engines' own beans come from their starters. */
@Configuration
@EnableConfigurationProperties({
    DownstreamProperties.class,
    LimitProperties.class,
    OrderEventsProperties.class,
    StageToggleProperties.class
})
class PaymentProcessConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    CaseStore caseStore(JdbcClient jdbc, ObjectMapper json) {
        return new JdbcCaseStore(jdbc, json);
    }

    @Bean
    ServiceTokenProvider serviceTokenProvider(DownstreamProperties props, Clock clock) {
        return new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), clock);
    }

    @Bean
    PaymentsGateway paymentsGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestPaymentsGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    LedgerGateway ledgerGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestLedgerGateway(RestClient.builder(), props, tokens);
    }

    @Bean
    AccountDirectory accountDirectory(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestAccountDirectory(RestClient.builder(), props, tokens);
    }

    @Bean
    CustomerGateway customerGateway(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestCustomerGateway(RestClient.builder(), props, tokens);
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
    AccountValidationSteps accountValidationSteps(LedgerGateway ledger, CustomerGateway customers,
                                                  PaymentsGateway payments, LimitDecisionLookup decisions) {
        return new AccountValidationService(ledger, customers, payments, decisions);
    }

    @Bean
    FundsReservationSteps fundsReservationSteps(LedgerGateway ledger) {
        return new FundsReservationService(ledger);
    }

    @Bean
    RailOnUsSteps railOnUsSteps(LedgerGateway ledger) {
        return new RailOnUsService(ledger);
    }

    @Bean
    PostingSteps postingSteps(LedgerGateway ledger) {
        return new PostingService(ledger);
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
    ProcessLauncher processLauncher(@Lazy ProcessEngine engine, StageToggleProperties stages) {
        return new EngineProcessLauncher(engine, stages);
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
    LimitDecisionLookup limitDecisionLookup(DecisionLogService log) {
        return new EngineLimitDecisionLookup(log);
    }

    @Bean
    PaymentService paymentService(CaseStore cases, ProcessLauncher launcher, AccountDirectory accounts, PaymentsGateway payments,
                                  LedgerGateway ledger, LimitDecisionLookup decisions, Clock clock, LimitProperties limit) {
        return new PaymentService(cases, launcher, accounts, payments, ledger, decisions, () -> Ulid.prefixed("pmt"), clock,
                limit.zone());
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "prc_idempotency"), new TransactionTemplate(tm), json);
    }

    @Bean
    ServiceAdapter createOrderStep(PaymentSteps steps) {
        return PaymentProcessSteps.createOrder(steps);
    }

    @Bean
    ServiceAdapter placeHoldStep(PaymentSteps steps) {
        return PaymentProcessSteps.placeHold(steps);
    }

    @Bean
    ServiceAdapter captureStep(PaymentSteps steps) {
        return PaymentProcessSteps.capture(steps);
    }

    @Bean
    ServiceAdapter completeOrderStep(PaymentSteps steps) {
        return PaymentProcessSteps.completeOrder(steps);
    }

    @Bean
    ServiceAdapter rejectOrderStep(PaymentSteps steps) {
        return PaymentProcessSteps.rejectOrder(steps);
    }

    @Bean
    ServiceTaskHandler recordLimitStep(PaymentSteps steps) {
        return PaymentProcessSteps.recordLimit(steps);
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
    ServiceAdapter billerStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.biller(steps);
    }

    @Bean
    ServiceTaskHandler validationProxyResultStep(AccountValidationSteps steps) {
        return SubprocessProcessSteps.validationProxyResult(steps);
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
    ServiceAdapter reserveFundsStep(FundsReservationSteps steps) {
        return SubprocessProcessSteps.reserveFunds(steps);
    }

    @Bean
    ServiceAdapter onusCreditRecheckStep(RailOnUsSteps steps) {
        return SubprocessProcessSteps.onUsCreditRecheck(steps);
    }

    @Bean
    ServiceAdapter ledgerPostPaymentStep(PostingSteps steps) {
        return SubprocessProcessSteps.postPayment(steps);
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
