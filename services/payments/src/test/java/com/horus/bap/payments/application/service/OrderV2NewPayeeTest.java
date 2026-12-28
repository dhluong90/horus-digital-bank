package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.BillerDirectory;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.PayeeRegistry;
import com.horus.bap.payments.application.port.out.PayeeRegistry.PayeeRecord;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import com.horus.bap.payments.domain.model.QrFacts;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Payments does not authorise one cent to a new payee without the customer's signature (D-165), whoever calls it. Satish (C-1001) pays;
 * a payee is known only when he saved it and already confirmed a payment to it.
 */
class OrderV2NewPayeeTest {

    static final String TENANT = OrderV2SubmitCrashTest.TENANT;
    static final String LIM = OrderV2SubmitCrashTest.LIM;
    static final Instant T0 = OrderV2SubmitCrashTest.T0;
    static final String PAYEE = "pye_01JD0000000000000000000001";
    static final String MOBILE = "+6591234567";
    static final String DEBTOR = "100-200001-1";
    static final String OWN = "100-200002-1";
    static final String ROHAN = "100-300001-1";
    static final Map<String, Object> TO_DBS = Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG");
    static final Map<String, Object> TO_PAYNOW = Map.of("kind", "PROXY", "proxyLookupId", "pxl_1");
    static final Map<String, Object> TO_QR = Map.of("kind", "PROXY", "proxyLookupId", "pxl_qr");

    final OrderV2SubmitCrashTest.InMemoryOrders store = new OrderV2SubmitCrashTest.InMemoryOrders();
    final PayeeRegistry payees = mock(PayeeRegistry.class);
    final ProxyLookupUseCase lookups = mock(ProxyLookupUseCase.class);
    final CoreAccounts core = mock(CoreAccounts.class);
    final PaymentHub hub = mock(PaymentHub.class);
    final StandingInstructionStore plans = mock(StandingInstructionStore.class);
    final Transactions tx = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    };
    final OrderV2Service service = new OrderV2Service(store, new OrderV2SubmitCrashTest.NoEvents(), hub,
            new OrderV2SubmitCrashTest.NoHolds(), new OrderV2SubmitCrashTest.RecordingLimits(), tx,
            new OrderV2Policy(Map.of("SG_FAST_ACCOUNT", "INSTANT"), Set.of(), Map.of(), Duration.ofMinutes(15), Duration.ofSeconds(60), false, Duration.ofHours(2),
                    Duration.ofMinutes(1)),
            Clock.fixed(T0, ZoneOffset.UTC), ZoneId.of("Asia/Singapore"), (t, c, k, token, a, b) -> {
                throw new AssertionError("nothing is signed here");
            }, "PAYMENT_ORDER_SIGN", lookups, payees, (t, p, type) -> Optional.empty(), BillerDirectory.NONE, null,
            new Scheduling(Map.of("SG_FAST_ACCOUNT", "BANK"), BusinessCalendar.everyDay(), 90, 3, plans, () -> "sin_1"));

    @BeforeEach
    void facts() {
        service.useAccounts(core);
        debtorBelongsTo("C-1001");
        when(core.facts(TENANT, OWN)).thenReturn(Optional.of(new AccountFacts(OWN, "C-1001", "SAVINGS", "SGD", "ACTIVE", List.of())));
        when(core.facts(TENANT, ROHAN)).thenReturn(Optional.of(new AccountFacts(ROHAN, "C-1002", "SAVINGS", "SGD", "ACTIVE", List.of())));
        when(lookups.get(TENANT, "pxl_1")).thenReturn(lookup("pxl_1", null));
        when(lookups.get(TENANT, "pxl_qr")).thenReturn(lookup("pxl_qr", new QrFacts("PAYNOW_MOBILE", "Ah Hock Noodles", null, null)));
    }

    private void debtorBelongsTo(String party) {
        when(core.facts(TENANT, DEBTOR)).thenReturn(Optional.of(new AccountFacts(DEBTOR, party, "EVERYDAY", "SGD", "ACTIVE", List.of())));
    }

    private static ProxyLookup lookup(String id, QrFacts qr) {
        return new ProxyLookup(TENANT, id, "C-1001", "PAYNOW_MOBILE", "MOBILE", MOBILE, "DBSSSGSG", null, "BEN L***", false,
                ProxyLookupStatus.CONFIRMED, T0.plusSeconds(600), T0, T0, "HUB-PXL-1", qr);
    }

    /** One cent, checked and ready to be authorised. */
    private PaymentOrderV2 validated(String paymentId, String type, String payeeId, Map<String, Object> creditor) {
        PaymentOrderV2 o = PaymentOrderV2.create(TENANT, paymentId, type, "C-1001", payeeId, DEBTOR, Money.ofMinor("SGD", 1), creditor,
                null, null, "7c9e6679-7425-40de-944b-e07fc1f90ae7", "E2E-" + paymentId, null, LocalDate.of(2026, 12, 9), T0)
                .validated("B** L***", T0).order();
        store.insert(o, "Satish Kumar");
        return o;
    }

    private void sign(PaymentOrderV2 o) {
        store.update(o.awaitingCustomer(LIM, T0).order().signed("sup_1", "PASSKEY", T0, ZoneId.of("Asia/Singapore"), T0).order());
    }

    private void refused(String paymentId) {
        assertThatThrownBy(() -> service.authorise(TENANT, paymentId, LIM, null, "corr-1")).as(paymentId)
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("CONTROL_OUTCOME_MISSING"));
        assertThat(store.find(TENANT, paymentId).orElseThrow().status()).isEqualTo(OrderStateV2.VALIDATED);
    }

    private void authorised(String paymentId) {
        service.authorise(TENANT, paymentId, LIM, null, "corr-1");
        assertThat(store.find(TENANT, paymentId).orElseThrow().authorisedAt()).as(paymentId).isNotNull();
    }

    private void saved(PayeeRecord p) {
        when(payees.find(TENANT, "C-1001", PAYEE)).thenReturn(Optional.of(p));
    }

    @Test
    void oneCentToAPayeeThatIsNotSavedIsRefusedUnsignedHoweverItIsPaid() {
        validated("p-account", "SG_FAST_ACCOUNT", null, TO_DBS);
        validated("p-paynow", "SG_P2P", null, TO_PAYNOW);
        validated("p-qr", "SG_P2P", null, TO_QR);
        validated("p-abroad", "SG_SWIFT_OUT", null, Map.of("kind", "OVERSEAS", "country", "US"));
        refused("p-account");
        refused("p-paynow");
        refused("p-qr");
        refused("p-abroad");
    }

    @Test
    void aPayeeThatWasPaidButNotSavedIsAskedAgain() {
        sign(validated("p-1", "SG_FAST_ACCOUNT", null, TO_DBS));
        authorised("p-1");
        validated("p-2", "SG_FAST_ACCOUNT", null, TO_DBS);
        refused("p-2");
    }

    /** A repeated call keeps the signature: nobody is asked twice for one payment. */
    @Test
    void aSignedPaymentIsAuthorisedOnTheFirstAndOnARepeatedCall() {
        sign(validated("p-1", "SG_P2P", null, TO_PAYNOW));
        authorised("p-1");
        authorised("p-1");
    }

    @Test
    void aSavedPayeeThatWasConfirmedBeforeIsNotAsked() {
        saved(new PayeeRecord(PAYEE, "C-1001", "0123456789", "DBSSSGSG", null, null, false));
        validated("p-1", "SG_FAST_ACCOUNT", PAYEE, TO_DBS);
        authorised("p-1");

        saved(new PayeeRecord(PAYEE, "C-1001", null, null, "MOBILE", MOBILE, false));
        validated("p-2", "SG_P2P", PAYEE, TO_PAYNOW);
        authorised("p-2");
        validated("p-3", "SG_P2P", PAYEE, TO_QR);
        refused("p-3"); // a QR code is new each time, whoever it names
    }

    /** A payment the bank refuses in its own checks is never handed to the hub, so it leaves the payee new. */
    @Test
    void aPayeeIsRememberedOnlyWhenTheConfirmedPaymentIsSent() {
        saved(new PayeeRecord(PAYEE, "C-1001", "0123456789", "DBSSSGSG", null, null, true));
        sign(validated("p-1", "SG_FAST_ACCOUNT", PAYEE, TO_DBS));
        authorised("p-1");
        when(hub.submit(anyString(), any())).thenReturn(new PaymentHub.Unavailable("hub down"));
        assertThatThrownBy(() -> service.submitToHub(TENANT, "p-1", "s-1", "corr-1")).isInstanceOf(ProblemException.class);
        verify(payees, never()).recordFirstPayment(anyString(), anyString(), anyString(), anyString());

        when(hub.submit(anyString(), any())).thenReturn(new PaymentHub.Unconfirmed("read timed out"));
        service.submitToHub(TENANT, "p-1", "s-1", "corr-1");
        service.submitToHub(TENANT, "p-1", "s-1", "corr-1");
        verify(payees).recordFirstPayment(TENANT, "C-1001", PAYEE, "first-payment:p-1");
    }

    @Test
    void aSentPaymentStaysSentWhenThePayeeCannotBeRemembered() {
        saved(new PayeeRecord(PAYEE, "C-1001", "0123456789", "DBSSSGSG", null, null, true));
        doThrow(new PayeeRegistry.Unavailable("customer down", null)).when(payees).recordFirstPayment(anyString(), anyString(), anyString(), anyString());
        sign(validated("p-1", "SG_FAST_ACCOUNT", PAYEE, TO_DBS));
        authorised("p-1");
        when(hub.submit(anyString(), any())).thenReturn(new PaymentHub.Unconfirmed("read timed out"));
        service.submitToHub(TENANT, "p-1", "s-1", "corr-1");
        assertThat(store.find(TENANT, "p-1").orElseThrow().submission()).isNotNull();
    }

    @Test
    void anOwnAccountIsKnownByItsOwnerInTheCoreNotByThePaymentType() {
        for (String type : List.of("INTERNAL_TRANSFER", "OWN_TRANSFER", "SG_INTERNAL_OWN")) {
            validated("own-" + type, type, null, Map.of("kind", "ACCOUNT", "accountNumber", OWN));
            authorised("own-" + type);
            validated("rohan-" + type, type, null, Map.of("kind", "ACCOUNT", "accountNumber", ROHAN));
            refused("rohan-" + type);
            validated("unknown-" + type, type, null, Map.of("kind", "ACCOUNT", "accountNumber", "100-999999-9"));
            refused("unknown-" + type);
            // The same digits at another bank are not the customer's account here.
            validated("bank-" + type, type, null, Map.of("kind", "ACCOUNT", "accountNumber", OWN, "bankCode", "DBSSSGSG"));
            refused("bank-" + type);
        }
    }

    /** Money from another customer's account is no payment between own accounts, also when the credited account is the customer's. */
    @Test
    void anOwnAccountPaidFromAnAccountOfAnotherCustomerAsksForTheCode() {
        debtorBelongsTo("C-1002");
        validated("p-1", "SG_INTERNAL_OWN", null, Map.of("kind", "ACCOUNT", "accountNumber", OWN));
        refused("p-1");
        plan("SG_INTERNAL_OWN", Map.of("kind", "ACCOUNT", "accountNumber", OWN));
        assertThat(service.approvalMissing(plans.find(TENANT, "sin_1").orElseThrow())).isTrue();
    }

    @Test
    void whenTheCoreCannotSayWhoOwnsTheAccountTheCallIsRepeatedLater() {
        CoreAccounts down = mock(CoreAccounts.class);
        when(down.facts(TENANT, OWN)).thenThrow(mock(CoreAccounts.CoreUnavailable.class));
        service.useAccounts(down);
        validated("p-1", "INTERNAL_TRANSFER", null, Map.of("kind", "ACCOUNT", "accountNumber", OWN));
        assertThatThrownBy(() -> service.authorise(TENANT, "p-1", LIM, null, "corr-1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("CORE_UNAVAILABLE"));
        service.useAccounts(core);
        authorised("p-1");
    }

    @Test
    void aBillerFromTheBanksListKeepsItsOwnRule() {
        validated("p-1", "SG_BILL", null, Map.of("kind", "BILLER", "billerCode", "SPSERV"));
        authorised("p-1");
        verify(core, never()).facts(anyString(), any());
    }

    @Test
    void aLaterPaymentOfAPlanUsesTheApprovalOfItsFirstPayment() {
        PaymentOrderV2 first = validated("p-1", "SG_FAST_ACCOUNT", null, TO_DBS);
        validated("p-2", "SG_FAST_ACCOUNT", null, TO_DBS);
        plan("SG_FAST_ACCOUNT", TO_DBS);

        refused("p-1"); // the first payment asks
        refused("p-2"); // and nothing of the plan runs before it was confirmed
        assertThat(service.approvalMissing(plans.find(TENANT, "sin_1").orElseThrow())).isTrue();
        sign(first);
        authorised("p-1");
        assertThat(service.approvalMissing(plans.find(TENANT, "sin_1").orElseThrow())).isFalse();
        authorised("p-2");
    }

    /** The first payment needed no code and did not go out: the later one is still not to a new payee, and creation says the same. */
    @Test
    void aPlanThatNeedsNoApprovalIsNotStoppedByAFirstPaymentThatFailed() {
        plan("SG_INTERNAL_OWN", Map.of("kind", "ACCOUNT", "accountNumber", OWN));
        validated("p-1", "SG_INTERNAL_OWN", null, Map.of("kind", "ACCOUNT", "accountNumber", OWN));
        assertThat(service.approvalMissing(plans.find(TENANT, "sin_1").orElseThrow())).isFalse();

        // The plan does not keep the saved payee, so the later order names none: the first payment's payee decides.
        plan("SG_FAST_ACCOUNT", TO_DBS);
        saved(new PayeeRecord(PAYEE, "C-1001", "0123456789", "DBSSSGSG", null, null, false));
        validated("p-1", "SG_FAST_ACCOUNT", PAYEE, TO_DBS);
        validated("p-2", "SG_FAST_ACCOUNT", null, TO_DBS);
        assertThat(service.approvalMissing(plans.find(TENANT, "sin_1").orElseThrow())).isFalse();
        authorised("p-2");
    }

    /** Payments p-1 and p-2 are the first two of the customer's plan. */
    private void plan(String type, Map<String, Object> creditor) {
        when(plans.find(TENANT, "sin_1")).thenReturn(Optional.of(new StandingInstruction(TENANT, "sin_1", "C-1001", type, DEBTOR,
                Money.ofMinor("SGD", 1), creditor, null, null, null, LocalDate.of(2026, 12, 9), StandingInstruction.Status.ACTIVE, 3, null, T0, T0)));
        when(plans.linkOf(TENANT, "p-1")).thenReturn(Optional.of(new OrderV2UseCase.Schedule(null, "sin_1", 1)));
        when(plans.linkOf(TENANT, "p-2")).thenReturn(Optional.of(new OrderV2UseCase.Schedule(null, "sin_1", 2)));
        when(plans.orderOf(TENANT, "sin_1", 1)).thenReturn(Optional.of("p-1"));
    }
}
