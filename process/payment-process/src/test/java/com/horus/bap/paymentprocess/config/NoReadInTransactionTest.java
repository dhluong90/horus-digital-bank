package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.paymentprocess.adapter.out.process.EngineProcessLauncher;
import com.horus.bap.paymentprocess.adapter.out.process.StageToggleProperties;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.service.PayeeNames;
import com.horus.bap.paymentprocess.application.service.PaymentService;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * No other service is asked while a transaction is open (#744), so a slow answer holds no database connection. The payment service, the
 * launcher and the request-key executor are the real ones; every gateway fails the test when it is called inside a transaction.
 */
class NoReadInTransactionTest {

    private static final String EVERYDAY = "100-200001-1";
    private static final String SAVINGS = "100-200002-9";
    private static final String ROHAN = "100-300001-5";
    private static final String PLAN = "sti_01JD0000000000000000000001";

    private final List<String> reads = new ArrayList<>();
    private final Map<String, PaymentCase> stored = new HashMap<>();
    private final Map<String, String> instances = new HashMap<>();
    private final List<StartRequest> started = new ArrayList<>();
    private boolean accountsDown;
    private boolean customerDown;
    private boolean paymentsDown;

    private final TransactionTemplate tx = new TransactionTemplate(new AbstractPlatformTransactionManager() {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    });
    private final Idempotency keys = mock(Idempotency.class);
    private final IdempotentExecutor idempotent = new IdempotentExecutor(keys, tx, JsonMapper.builder().build());
    private PaymentService payments;

    private void asked(String what) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).as("a transaction is open while asking: %s", what).isFalse();
        reads.add(what);
    }

    @BeforeEach
    void setUp() {
        when(keys.claim(anyString(), anyString(), anyString(), anyString())).thenReturn(new Idempotency.Claim(false, 0, null));
        AccountDirectory accounts = (tenant, customer, account) -> {
            asked("account " + account);
            if (accountsDown && SAVINGS.equals(account)) {
                throw new DownstreamUnavailableException("payments", null);
            }
            return Optional.of(new AccountDirectory.OwnedAccount(account, "SGD"));
        };
        CustomerGateway customers = mock(CustomerGateway.class);
        when(customers.payeeFacts("bank-a", "C-1001", "pye_1")).thenAnswer(i -> {
            asked("payee");
            if (customerDown) {
                throw new DownstreamUnavailableException("customer", null);
            }
            return Optional.of(new CustomerGateway.PayeeFacts("pye_1", "C-1001", false, ROHAN, "HORUSSGSG", null));
        });
        when(customers.payeeFacts("bank-a", "C-1001", "pye_2")).thenAnswer(i -> {
            asked("payee");
            return Optional.of(new CustomerGateway.PayeeFacts("pye_2", "C-1001", false, null, null, "+6591234567"));
        });
        PaymentsGateway names = mock(PaymentsGateway.class);
        when(names.ownBankName(any(), any(), any(), any())).thenAnswer(i -> {
            asked("name");
            return new PaymentsGateway.OwnBankName("Rohan Nair", null);
        });
        when(names.proxyPayee("bank-a", "pxl_1")).thenAnswer(i -> {
            asked("paynow");
            if (paymentsDown) {
                throw new DownstreamUnavailableException("payments", null);
            }
            return Optional.of(new PaymentsGateway.ProxyPayee("pxl_1", "bank-a", "C-1001", "CONFIRMED", "MOBILE", "+6591234567", null));
        });
        CaseStore cases = mock(CaseStore.class);
        when(cases.find(any(), any())).thenAnswer(i -> Optional.ofNullable(stored.get(i.<String>getArgument(1))));
        doAnswer(i -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return stored.put(i.<PaymentCase>getArgument(0).paymentId(), i.getArgument(0));
        }).when(cases).insert(any());
        doAnswer(i -> instances.put(i.getArgument(1), i.getArgument(2))).when(cases).setInstanceId(any(), any(), any());
        ProcessEngine engine = mock(ProcessEngine.class, RETURNS_DEEP_STUBS);
        var instance = engine.start(any(StartRequest.class));
        when(instance.id()).thenReturn("pri_1");
        when(engine.start(any(StartRequest.class))).thenAnswer(i -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            started.add(i.getArgument(0));
            return instance;
        });
        PaymentTypeCatalog types = new PaymentTypeCatalog(Map.of(
                "OWN_TRANSFER", new PaymentTypeCatalog.Settings("ON_US_ACCOUNT", CreditorKind.OWN_ACCOUNT),
                "SG_P2P", new PaymentTypeCatalog.Settings("PROXY", CreditorKind.PROXY),
                "SG_FAST_ACCOUNT", new PaymentTypeCatalog.Settings("SG_BANK_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT)));
        payments = new PaymentService(cases,
                new EngineProcessLauncher(engine, StageToggleProperties.defaults(), types, EngineProcessLauncher.payeeNewness(customers, names)),
                accounts, null, () -> "pmt_1", Clock.systemUTC(), ZoneId.of("Asia/Singapore"), types, null, Duration.ofHours(1), null, null,
                new PayeeNames(names, customers, Set.of("HORUSSGSG"), Clock.systemUTC()));
    }

    private static StartPayment pay(String type, String ownAccount, ExternalCreditor to, String payeeId, ScheduleSpec schedule) {
        return new StartPayment("bank-a", "C-1001", type, EVERYDAY, ownAccount, to, Money.ofMinor("SGD", 2_500), "Rent", null, payeeId, null,
                null, "MOBILE", null, null, null, schedule);
    }

    private static StartPayment toRohan() {
        return pay("SG_FAST_ACCOUNT", null, ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), "pye_1", null);
    }

    private static StartPayment toSavings(ScheduleSpec schedule) {
        return pay("OWN_TRANSFER", SAVINGS, null, null, schedule);
    }

    /** To the saved PayNow payee pye_2, by the name check pxl_1. */
    private static StartPayment payNow(String qrPayload, ScheduleSpec schedule) {
        return new StartPayment("bank-a", "C-1001", "SG_P2P", EVERYDAY, null, null, Money.ofMinor("SGD", 1), "Lunch", null, "pye_2", "pxl_1",
                qrPayload, "MOBILE", null, null, null, schedule);
    }

    private static ScheduleSpec secondOfThePlan() {
        return new ScheduleSpec(LocalDate.parse("2027-02-01"), null, null, null, null, null, PLAN, 2);
    }

    /** As the controller does it. */
    private void request(StartPayment c) {
        idempotent.execute("bank-a", "startPayment:C-1001", "k-1", "{}", 202, String.class, () -> payments.prepare(c),
                p -> payments.start(p).paymentId());
    }

    @Test
    void aPaymentToASavedPayeeAsksEverythingFirst() {
        request(toRohan());
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee", "name", "payee");
        assertThat(started.getFirst().variables()).containsEntry("payeeNew", false).containsEntry("payeeId", "pye_1")
                .containsEntry("creditorAccountId", ROHAN).containsEntry("creditorName", "Rohan Nair");
    }

    /** Two services answer whether a saved PayNow payee is new: customer has its number, payments has the number the name check was made for. */
    @Test
    void aPayNowPaymentToASavedPayeeAsksBothServicesFirst() {
        request(payNow(null, null));
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee", "paynow");
        assertThat(started.getFirst().variables()).containsEntry("payeeNew", false).containsEntry("payeeId", "pye_2")
                .containsEntry("proxyLookupId", "pxl_1");
    }

    /** A QR code is new each time: the saved payee named with it is dropped before anybody is asked about it. */
    @Test
    void aScannedQrPaymentDropsTheSavedPayeeAndIsNew() {
        var prepared = payments.prepare(payNow("00020101021126", null));
        assertThat(reads).containsExactly("account " + EVERYDAY);
        assertThat(prepared.payment().payeeId()).isNull();
        assertThat(prepared.payeeNew()).isTrue();
    }

    @Test
    void aLaterPayNowPaymentOfAPlanAsksBothServicesFirst() {
        var plans = PaymentProcessConfig.occurrenceLaunch(payments, tx);
        plans.start(payNow(null, secondOfThePlan()));
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee", "paynow");
        assertThat(started.getFirst().variables()).containsEntry("payeeNew", false);

        // Left behind by a crash before its process started: both are asked again, for the stored payment.
        reads.clear();
        instances.clear();
        plans.start(payNow(null, secondOfThePlan()));
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee", "paynow");
        assertThat(started).hasSize(2);
        assertThat(started.getLast().variables()).containsEntry("payeeNew", false);
    }

    @Test
    void aPayNowNameCheckThatCannotBeReadCountsAsNew() {
        paymentsDown = true;
        request(payNow(null, null));
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee", "paynow");
        assertThat(started.getFirst().variables()).containsEntry("payeeNew", true);
    }

    /** The same saved payee, stored with another account: the answer read for the account of ours does not count for it. */
    @Test
    void theAnswerForOneAccountOfAPayeeIsNotUsedForAnother() {
        var ours = payments.prepare(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), "pye_1", secondOfThePlan()));
        assertThat(ours.payeeNew()).isFalse();
        PaymentCase theirs = payments.prepare(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.of("0123456789", "DBSSSGSG", "Tan Mei Ling"),
                "pye_1", secondOfThePlan())).payment();
        stored.put(theirs.paymentId(), theirs);
        tx.execute(s -> payments.start(ours));
        assertThat(started.getFirst().variables()).containsEntry("creditorAccountId", "0123456789").containsEntry("payeeNew", true);
    }

    @Test
    void aTransferBetweenOwnAccountsAsksForBothAccountsFirst() {
        request(toSavings(null));
        assertThat(reads).containsExactly("account " + EVERYDAY, "account " + SAVINGS);
        assertThat(started.getFirst().variables()).containsEntry("creditorAccountId", SAVINGS);
    }

    @Test
    void aLaterPaymentOfAPlanAsksEverythingFirst() {
        var plans = PaymentProcessConfig.occurrenceLaunch(payments, tx);
        plans.start(toSavings(secondOfThePlan()));
        assertThat(reads).containsExactly("account " + EVERYDAY, "account " + SAVINGS);

        reads.clear();
        plans.start(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), null,
                new ScheduleSpec(LocalDate.parse("2027-02-01"), null, null, null, null, null, PLAN, 3)));
        assertThat(reads).containsExactly("account " + EVERYDAY, "name");
        assertThat(started).hasSize(2);
    }

    /** The case was stored and its process never started: the second start asks about the stored payee, before the transaction. */
    @Test
    void aCaseFoundAgainAfterACrashAsksNothingInsideEither() {
        PaymentCase left = payments.prepare(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), "pye_1",
                secondOfThePlan())).payment();
        stored.put(left.paymentId(), left);
        reads.clear();
        PaymentProcessConfig.occurrenceLaunch(payments, tx).start(toSavings(secondOfThePlan()));
        assertThat(reads).containsExactly("account " + EVERYDAY, "payee");
        assertThat(started).hasSize(1);
        assertThat(instances).containsOnlyKeys(left.paymentId());
        assertThat(started.getFirst().variables()).containsEntry("creditorAccountId", ROHAN).containsEntry("payeeNew", false);
    }

    /** Another copy stored the occurrence with another payee between the two steps: the answer read for our payee does not count for it. */
    @Test
    void theAnswerForOnePayeeIsNotUsedForAnother() {
        var ours = payments.prepare(toSavings(secondOfThePlan()));
        PaymentCase theirs = payments.prepare(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), "pye_1",
                secondOfThePlan())).payment();
        stored.put(theirs.paymentId(), theirs);
        tx.execute(s -> payments.start(ours));
        assertThat(started.getFirst().variables()).containsEntry("payeeId", "pye_1").containsEntry("payeeNew", true);
    }

    @Test
    void whenTheAccountToPayIntoCannotBeReadNothingStartsAndTheKeyIsFree() {
        accountsDown = true;
        assertThatThrownBy(() -> request(toSavings(null))).isInstanceOf(DownstreamUnavailableException.class);
        assertThat(stored).isEmpty();
        assertThat(started).isEmpty();
        verify(keys).abandon("bank-a", "startPayment:C-1001", "k-1");
        verify(keys, never()).complete(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any());
    }

    /** As before: a payee that cannot be read counts as new, so the customer confirms the payment. */
    @Test
    void aPayeeThatCannotBeReadCountsAsNew() {
        customerDown = true;
        request(pay("SG_FAST_ACCOUNT", null, ExternalCreditor.of("0123456789", "DBSSSGSG", "Tan Mei Ling"), "pye_1", null));
        assertThat(started.getFirst().variables()).containsEntry("payeeNew", true);
    }
}
