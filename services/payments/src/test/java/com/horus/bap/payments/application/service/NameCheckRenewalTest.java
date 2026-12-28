package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.out.NameCheckRenewalStore;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.application.service.NameCheckRenewal.Reason;
import com.horus.bap.payments.application.service.OrderV2SubmitCrashTest.InMemoryOrders;
import com.horus.bap.payments.application.service.OrderV2SubmitCrashTest.NoEvents;
import com.horus.bap.payments.application.service.OrderV2SubmitCrashTest.NoHolds;
import com.horus.bap.payments.application.service.OrderV2SubmitCrashTest.RecordingLimits;
import com.horus.bap.payments.application.service.ProxyLookupServiceTest.InMemoryBudget;
import com.horus.bap.payments.application.service.ProxyLookupServiceTest.InMemoryProxyLookupStore;
import com.horus.bap.payments.application.service.ProxyLookupServiceTest.MutableClock;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import com.horus.bap.payments.domain.model.QrFacts;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Satish pays SGD 50.00 by PayNow to Tan Wei Ming at DBS. The payment was released an hour after the name check ended, and the payee is
 * looked up again before it is sent (#701).
 */
class NameCheckRenewalTest {

    static final String TENANT = "bank-a";
    static final String P1 = "pmt_01JD00000000000000000000R1";
    static final String LOOKUP = "pxl_01JD00000000000000000000R1";
    static final String LIM = "lim_01JD00000000000000000000R1";
    static final Instant T0 = Instant.parse("2026-12-28T02:00:00Z");
    static final Instant OLD_END = T0.minusSeconds(3600);
    static final Instant NEW_END = T0.plusSeconds(600);

    final MutableClock clock = new MutableClock(T0);
    final InMemoryOrders orders = new InMemoryOrders();
    final InMemoryProxyLookupStore lookups = new InMemoryProxyLookupStore();
    final Renewals renewals = new Renewals();
    final RecordingLimits limits = new RecordingLimits();
    final Hub hub = new Hub();
    final List<String> observed = new ArrayList<>();
    boolean open;
    final Transactions tx = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            open = true;
            try {
                return work.get();
            } finally {
                open = false;
            }
        }
    };
    final OrderV2Policy policy = new OrderV2Policy(Map.of("SG_P2P", "INSTANT"), Set.of(), Map.of("INSTANT", Duration.ofSeconds(30)),
            Duration.ofMinutes(15), Duration.ofSeconds(60), false, Duration.ofHours(2), Duration.ofMinutes(1), Set.of("SG_P2P"), Map.of());
    final ProxyLookupService budget = new ProxyLookupService(lookups, new InMemoryBudget(), ProxyLookupServiceTest.POLICY, hub, clock, () -> "x");
    final NameCheckRenewal renewal = new NameCheckRenewal(orders, lookups, budget, renewals, hub, policy,
            new NameCheckRenewal.Tries(Duration.ofSeconds(6), Duration.ofSeconds(2)), clock, t -> clock.advanceSeconds(t.toSeconds()),
            r -> observed.add(r == null ? "RENEWED" : r.name()));
    final OrderV2Service service = new OrderV2Service(orders, new NoEvents(), hub, new NoHolds(), limits, tx, policy, clock,
            ZoneId.of("Asia/Singapore"), (t, c, k, token, a, b) -> {
                throw new AssertionError("the submit path never spends a step-up");
            }, "PAYMENT_ORDER_SIGN", budget);

    @BeforeEach
    void released() {
        service.useNameCheckRenewal(renewal);
        PaymentOrderV2 o = PaymentOrderV2.create(TENANT, P1, "SG_P2P", "C-1001", null, "100-200001-1", Money.ofMinor("SGD", 5_000),
                Map.of("kind", "PROXY", "proxyLookupId", LOOKUP), "Dinner", null, "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                "E2E01JD00000000000000000000R1", null, LocalDate.of(2026, 12, 28), T0);
        orders.insert(o.validated("TAN W** M***", T0).order().authorised(LIM, null, T0).order(), "Satish");
        lookups.insert(lookup("PAYNOW_MOBILE", ProxyLookupStatus.CONFIRMED, "HUB-OLD", null, "Tan Wei Ming", OLD_END));
        renewals.released = true;
        hub.answer(found("Tan Wei Ming", "DBSSSGSG", "TAN W** M***"));
    }

    static ProxyLookup lookup(String method, ProxyLookupStatus status, String hubId, QrFacts qr, String name, Instant end) {
        return new ProxyLookup(TENANT, LOOKUP, "C-1001", method, "MOBILE", "+6591234567", "DBSSSGSG", null, "TAN W** M***", false, status, end,
                OLD_END.minusSeconds(900), OLD_END.minusSeconds(800), hubId, qr, name);
    }

    static PaymentHub.ProxyFound found(String name, String bank, String masked) {
        return new PaymentHub.ProxyFound("HUB-NEW", masked, bank, NEW_END, name);
    }

    private PaymentOrderV2 submit(String key) {
        return service.submitToHub(TENANT, P1, key, "corr-1").order();
    }

    private ProxyLookup stored() {
        return lookups.find(TENANT, LOOKUP).orElseThrow();
    }

    private void assertRefused(PaymentOrderV2 order, Reason reason) {
        assertThat(order.status()).isEqualTo(OrderStateV2.FAILED);
        assertThat(order.toString()).doesNotContain(reason.name());
        assertThat(hub.sent).isEmpty();
        assertThat(limits.calls).containsExactly("release " + LIM);
        assertThat(renewals.saved).singleElement().satisfies(r -> assertThat(r.reason()).isEqualTo(reason.name()));
        assertThat(observed).containsExactly(reason.name());
        assertThat(stored().hubLookupId()).isEqualTo("HUB-OLD");
        assertThat(stored().expiresAt()).isEqualTo(OLD_END);
    }

    @Test
    void theSamePayeeIsPaidByTheReferenceThatWasCompared() {
        PaymentOrderV2 order = submit("s1");

        assertThat(order.status()).isEqualTo(OrderStateV2.ROUTED);
        assertThat(hub.sent).containsExactly("HUB-NEW");
        assertThat(hub.askedInTransaction).isFalse();
        assertThat(limits.calls).containsExactly("pin " + LIM);
        // Only the reference and the end changed
        assertThat(stored()).isEqualTo(lookup("PAYNOW_MOBILE", ProxyLookupStatus.CONFIRMED, "HUB-NEW", null, "Tan Wei Ming", NEW_END));
        assertThat(renewals.saved).singleElement().satisfies(r -> {
            assertThat(r.reason()).isNull();
            assertThat(r.oldReference()).isEqualTo("HUB-OLD");
            assertThat(r.newReference()).isEqualTo("HUB-NEW");
            assertThat(r.submitKey()).isEqualTo("s1");
            assertThat(r.toString()).doesNotContainIgnoringCase("Tan").doesNotContain("91234567");
        });
        assertThat(observed).containsExactly("RENEWED");
    }

    @Test
    void aCheckThatHasNotEndedYetIsRenewedToo() {
        lookups.insert(lookup("PAYNOW_MOBILE", ProxyLookupStatus.CONFIRMED, "HUB-OLD", null, "Tan Wei Ming", T0.plusSeconds(60)));

        submit("s1");

        assertThat(hub.sent).containsExactly("HUB-NEW");
    }

    @Test
    void theNewEndIsNeverLaterThanTheBanksOwnValidity() {
        hub.answer(new PaymentHub.ProxyFound("HUB-NEW", "TAN W** M***", "DBSSSGSG", T0.plusSeconds(86_400), "Tan Wei Ming"));

        submit("s1");

        assertThat(stored().expiresAt()).isEqualTo(T0.plusSeconds(900));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {"TAN WEI MING", "tan  wei   ming", "\" Tan Wei Ming \""})
    void onlyCaseAndSpacesMayDiffer(String name) {
        hub.answer(found(name, "DBSSSGSG", "TAN W** M***"));

        submit("s1");

        assertThat(hub.sent).containsExactly("HUB-NEW");
    }

    @ParameterizedTest
    @CsvSource({
        "Tan Wei Min, DBSSSGSG, TAN W** M***, PAYEE_CHANGED",
        "Tan Wei-Ming, DBSSSGSG, TAN W** M***, PAYEE_CHANGED",
        "Tan Wei Ming, OCBCSGSG, TAN W** M***, PAYEE_CHANGED",
        "Tan Wei Ming, DBSSSGSG, TAN W** M**, PAYEE_CHANGED",
        ", DBSSSGSG, TAN W** M***, ANSWER_INCOMPLETE",
        "' ', DBSSSGSG, TAN W** M***, ANSWER_INCOMPLETE",
        "TAN W** M***, DBSSSGSG, TAN W** M***, ANSWER_INCOMPLETE",
        "Tan Wei Ming, , TAN W** M***, ANSWER_INCOMPLETE",
        "Tan Wei Ming, DBSSSGSG, , ANSWER_INCOMPLETE"})
    void anyOtherAnswerSendsNothing(String name, String bank, String masked, Reason reason) {
        hub.answer(found(name, bank, masked));

        assertRefused(submit("s1"), reason);
        assertThat(hub.asked).isEqualTo(1);
    }

    @Test
    void aPayeeThatIsNoLongerRegisteredIsRefused() {
        hub.answer(new PaymentHub.ProxyMissing());

        assertRefused(submit("s1"), Reason.NOT_REGISTERED);
    }

    @ParameterizedTest
    @CsvSource(value = {"NULL", "TAN W** M***", "tan  w** m***"}, nullValues = "NULL")
    void aCheckWithoutAFullNameIsRefusedWithoutAskingTheHub(String name) {
        lookups.insert(lookup("PAYNOW_MOBILE", ProxyLookupStatus.CONFIRMED, "HUB-OLD", null, name, OLD_END));

        assertThat(renewal.renewable(TENANT, LOOKUP)).contains(false);
        assertRefused(submit("s1"), Reason.NOTHING_TO_COMPARE);
        assertThat(hub.asked).isZero();
    }

    @Test
    void aHubThatIsDownOnceIsAskedAgain() {
        hub.answer(null, found("Tan Wei Ming", "DBSSSGSG", "TAN W** M***"));

        submit("s1");

        assertThat(hub.asked).isEqualTo(2);
        assertThat(hub.sent).containsExactly("HUB-NEW");
    }

    @Test
    void aHubThatStaysDownIsAskedThreeTimesInsideTheWindow() {
        hub.answer((PaymentHub.ProxyAnswer) null);

        assertRefused(submit("s1"), Reason.NO_ANSWER);
        assertThat(hub.asked).isEqualTo(3);
        assertThat(clock.instant()).isEqualTo(T0.plusSeconds(4));
    }

    @Test
    void aSlowHubGetsNoNewQuestionAfterTheWindow() {
        hub.secondsPerAnswer = 5;
        hub.answer(new PaymentHub.ProxyThrottled(30L));

        assertRefused(submit("s1"), Reason.NO_ANSWER);
        assertThat(hub.asked).isEqualTo(1);
    }

    @Test
    void theCapOfTheOrderIsNotPassed() {
        for (int i = 0; i < 3; i++) {
            assertThat(budget.spendRecheck(TENANT, P1)).isTrue();
        }

        assertRefused(submit("s1"), Reason.TRIES_USED);
        assertThat(hub.asked).isZero();
    }

    @Test
    void aNewCheckThatHasAlreadyEndedIsRefused() {
        hub.answer(new PaymentHub.ProxyFound("HUB-NEW", "TAN W** M***", "DBSSSGSG", T0, "Tan Wei Ming"));

        assertRefused(submit("s1"), Reason.NEW_CHECK_ENDED);
    }

    @ParameterizedTest
    @CsvSource({"TAN WXX MXXX, TAN WXX MXXX", "Tan W\u2022\u2022 M\u2022\u2022\u2022, TAN  W\u2022\u2022 M\u2022\u2022\u2022"})
    void aNameThatIsTheMaskedNameIsNoFullNameWhateverHidesIt(String registered, String masked) {
        assertThat(ProxyLookup.comparable(registered, "DBSSSGSG", masked)).isFalse();
        assertThat(ProxyLookup.comparable("Tan Wei Ming", "DBSSSGSG", masked)).isTrue();
    }

    @Test
    void theServiceDoesNotStartWhenARenewalCanOutlastTheProcess() {
        var defaults = new com.horus.bap.payments.config.ProxyLookupProperties.Renewal(Duration.ofSeconds(6), Duration.ofSeconds(2));
        defaults.requireAnswerInTime(Duration.ofSeconds(2), Duration.ofSeconds(8)); // 16 seconds
        defaults.requireAnswerInTime(Duration.ofSeconds(2), Duration.ofSeconds(10)); // 18 seconds, the most
        var longest = new com.horus.bap.payments.config.ProxyLookupProperties.Renewal(Duration.ofSeconds(10), Duration.ofSeconds(2));
        assertThatThrownBy(() -> longest.requireAnswerInTime(Duration.ofSeconds(2), Duration.ofSeconds(8)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PT20S").hasMessageContaining("PT18S");
    }

    @Test
    void aCheckThatChangedSinceItWasReadIsRefused() {
        hub.whileAsked = () -> lookups.renew(TENANT, LOOKUP, "HUB-OTHER", NEW_END);

        PaymentOrderV2 order = submit("s1");

        assertThat(order.status()).isEqualTo(OrderStateV2.FAILED);
        assertThat(renewals.saved.getFirst().reason()).isEqualTo("CHECK_CHANGED");
        assertThat(stored().hubLookupId()).isEqualTo("HUB-OTHER");
        assertThat(hub.sent).isEmpty();
    }

    @Test
    void theSameKeyAsksAndSendsOnce() {
        submit("s1");
        submit("s1");

        assertThat(hub.asked).isEqualTo(1);
        assertThat(hub.sent).hasSize(1);
        assertThat(renewals.saved).hasSize(1);
        assertThatThrownBy(() -> submit("s2")).isInstanceOfSatisfying(ProblemException.class,
                e -> assertThat(e.code()).isEqualTo("PAYMENT_ALREADY_SUBMITTED"));
        assertThat(hub.asked).isEqualTo(1);
    }

    @Test
    void afterNothingWasSentTheSameReferenceIsUsedAgainWithoutAQuestion() {
        hub.unavailable = true;
        assertThatThrownBy(() -> submit("s1")).isInstanceOf(ProblemException.class);
        hub.unavailable = false;

        submit("s2");

        assertThat(hub.asked).isEqualTo(1);
        assertThat(hub.sent).containsExactly("HUB-NEW", "HUB-NEW");
        assertThat(renewals.saved).hasSize(1);
        assertThat(observed).containsExactly("RENEWED");
    }

    @Test
    void aRenewalThatHasEndedIsNotRenewedAgain() {
        hub.unavailable = true;
        assertThatThrownBy(() -> submit("s1")).isInstanceOf(ProblemException.class);
        hub.unavailable = false;
        clock.advanceSeconds(600);

        assertThat(renewal.renewable(TENANT, LOOKUP)).contains(false);
        assertThat(submit("s2").status()).isEqualTo(OrderStateV2.FAILED);
        assertThat(hub.asked).isEqualTo(1);
        assertThat(renewals.saved.getLast().reason()).isEqualTo("RENEWAL_ENDED");
    }

    @Test
    void aPaymentThatWasNotReleasedKeepsTheOldRule() {
        renewals.released = false;

        assertThat(renewal.renewable(TENANT, LOOKUP)).isEmpty();
        assertThatThrownBy(() -> submit("s1")).isInstanceOf(ProblemException.class);
        assertThat(hub.sent).isEmpty();
        assertThat(renewals.saved).isEmpty();
    }

    @Test
    void aScannedQrARecordedLookupAndAnUnconfirmedOneAreNeverRenewed() {
        for (ProxyLookup l : List.of(
                lookup("SGQR", ProxyLookupStatus.CONFIRMED, "HUB-OLD", new QrFacts("PAYNOW_MOBILE", "Hawker", null, null), "Tan Wei Ming", OLD_END),
                lookup(null, ProxyLookupStatus.CONFIRMED, null, null, "Tan Wei Ming", OLD_END),
                lookup("PAYNOW_MOBILE", ProxyLookupStatus.PENDING, "HUB-OLD", null, "Tan Wei Ming", OLD_END))) {
            lookups.insert(l);
            assertThat(renewal.renewable(TENANT, LOOKUP)).isEmpty();
            assertThatThrownBy(() -> submit("s1")).isInstanceOf(ProblemException.class);
            assertThat(hub.sent).isEmpty();
        }
        assertThat(renewals.saved).isEmpty();
    }

    @Test
    void renewableIsAnsweredForAReleasedPaymentOnly() {
        assertThat(renewal.renewable(TENANT, LOOKUP)).contains(true);
        assertThat(renewal.renewable("bank-b", LOOKUP)).isEmpty();
        assertThat(renewal.renewable(TENANT, "pxl_other")).isEmpty();
        assertThat(hub.asked).isZero();
    }

    // ---- fakes ------------------------------------------------------------------------------------------------------

    static final class Renewals implements NameCheckRenewalStore {
        final List<Renewal> saved = new ArrayList<>();
        boolean released;

        @Override
        public boolean released(String tenantId, String paymentId, String partyId) {
            return released && TENANT.equals(tenantId) && P1.equals(paymentId) && "C-1001".equals(partyId);
        }

        @Override
        public Optional<String> paymentOf(String tenantId, String lookupId) {
            return TENANT.equals(tenantId) && LOOKUP.equals(lookupId) ? Optional.of(P1) : Optional.empty();
        }

        @Override
        public Optional<Renewal> renewed(String tenantId, String paymentId) {
            return saved.stream().filter(r -> r.reason() == null).findFirst();
        }

        @Override
        public void save(Renewal renewal) {
            saved.add(renewal);
        }
    }

    /** Answers in order, the last one for good; null is a hub that is down. */
    final class Hub implements PaymentHub {
        private List<ProxyAnswer> answers = List.of();
        final List<String> sent = new ArrayList<>();
        int asked;
        int secondsPerAnswer;
        boolean askedInTransaction;
        boolean unavailable;
        Runnable whileAsked = () -> { };

        void answer(ProxyAnswer... next) {
            answers = new ArrayList<>(java.util.Arrays.asList(next));
        }

        @Override
        public ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue) {
            askedInTransaction |= open;
            clock.advanceSeconds(secondsPerAnswer);
            ProxyAnswer a = answers.get(Math.min(asked++, answers.size() - 1));
            whileAsked.run();
            if (a == null) {
                throw new HubDown("down", null);
            }
            return a;
        }

        @Override
        public SubmitOutcome submit(String tenantId, Instruction i) {
            sent.add(i.proxyLookupId());
            return unavailable ? new Unavailable("down")
                    : new Acknowledged(new HubUpdate(HubStatus.ACCP, "HUB-77", null, null, clock.instant(), 1L, null));
        }

        @Override
        public StatusAnswer status(String tenantId, String endToEndId) {
            throw new AssertionError("no status query here");
        }
    }
}
