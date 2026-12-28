package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Step;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Transition;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** An order that waits for its customer keeps its limit reservation, and every end of the order gives it back (#716, D-155). */
class OrderV2AwaitCustomerTest {

    static final String TENANT = OrderV2SubmitCrashTest.TENANT;
    static final String P1 = OrderV2SubmitCrashTest.P1;
    static final String LIM = OrderV2SubmitCrashTest.LIM;

    final OrderV2SubmitCrashTest.InMemoryOrders store = new OrderV2SubmitCrashTest.InMemoryOrders();
    boolean lapsed;
    final OrderV2SubmitCrashTest.RecordingLimits limits = new OrderV2SubmitCrashTest.RecordingLimits();
    final OrderLimits guarded = new OrderLimits() {
        @Override
        public void pinForSubmission(String tenantId, String reservationId, String paymentId) {
            if (lapsed) {
                throw new LimitReservationLapsed(reservationId, "EXPIRED");
            }
            limits.pinForSubmission(tenantId, reservationId, paymentId);
        }

        @Override
        public void consumeOnSettlement(String tenantId, String reservationId, String paymentId, String correlationId) {
            limits.consumeOnSettlement(tenantId, reservationId, paymentId, correlationId);
        }

        @Override
        public void releaseOnFailure(String tenantId, String reservationId, String paymentId, String correlationId) {
            limits.releaseOnFailure(tenantId, reservationId, paymentId, correlationId);
        }
    };
    final Transactions tx = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    };
    final OrderV2Service service = new OrderV2Service(store, new OrderV2SubmitCrashTest.NoEvents(), new OrderV2SubmitCrashTest.ScriptedHub(),
            new OrderV2SubmitCrashTest.NoHolds(), guarded, tx,
            new OrderV2Policy(Map.of("OWN_TRANSFER", "INSTANT"), Set.of(), Map.of("INSTANT", Duration.ofSeconds(30)), Duration.ofMinutes(15),
                    Duration.ofSeconds(60), false, Duration.ofHours(2), Duration.ofMinutes(1)),
            Clock.fixed(OrderV2SubmitCrashTest.T0, ZoneOffset.UTC), ZoneId.of("Asia/Singapore"), (t, c, k, token, a, b) -> {
                throw new AssertionError("nothing is signed here");
            }, "PAYMENT_ORDER_SIGN");

    /** Tan Wei Ming's SGD 250.00 payment, checked and ready for his confirmation. */
    private void validated() {
        store.insert(PaymentOrderV2.create(TENANT, P1, "OWN_TRANSFER", "C-1001", null, "100-200001-1", Money.ofMinor("SGD", 25_000),
                Map.of("kind", "ACCOUNT", "accountNumber", "0123456789"), null, null, "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                OrderV2SubmitCrashTest.E2E, null, LocalDate.of(2026, 12, 9), OrderV2SubmitCrashTest.T0)
                .validated("T** W** M***", OrderV2SubmitCrashTest.T0).order(), "Tan Wei Ming");
    }

    private OrderStateV2 state() {
        return store.find(TENANT, P1).orElseThrow().status();
    }

    @Test
    void askingTheCustomerPinsTheReservationAndTheTimeoutGivesItBack() {
        validated();
        service.transition(TENANT, P1, Transition.requestAuthorisation(LIM), "corr-1");
        assertThat(state()).isEqualTo(OrderStateV2.PENDING_AUTH);
        assertThat(limits.calls).containsExactly("pin " + LIM);

        service.transition(TENANT, P1, Transition.of(Step.EXPIRE), "corr-1");
        assertThat(state()).isEqualTo(OrderStateV2.EXPIRED);
        assertThat(limits.calls).containsExactly("pin " + LIM, "release " + LIM);
    }

    @Test
    void anOrderStoppedAfterTheConfirmationGivesTheReservationBack() {
        validated();
        service.transition(TENANT, P1, Transition.requestAuthorisation(LIM), "corr-1");
        PaymentOrderV2 waiting = store.find(TENANT, P1).orElseThrow();
        store.update(waiting.signed("auth-1", "BIOMETRIC", OrderV2SubmitCrashTest.T0, ZoneOffset.UTC, OrderV2SubmitCrashTest.T0).order());

        service.transition(TENANT, P1, new Transition(Step.REJECT, "PAYMENT_BLOCKED", "PAYMENT_BLOCKED", null), "corr-1");
        assertThat(limits.calls).containsExactly("pin " + LIM, "release " + LIM);
    }

    @Test
    void aReservationThatAlreadyEndedMeansTheCustomerIsNotAsked() {
        validated();
        lapsed = true;
        assertThatThrownBy(() -> service.transition(TENANT, P1, Transition.requestAuthorisation(LIM), "corr-1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("PAYMENT_STATE_CONFLICT"));
        assertThat(state()).isEqualTo(OrderStateV2.VALIDATED);
    }

    @Test
    void aCallerThatNamesNoReservationWorksAsBefore() {
        validated();
        service.transition(TENANT, P1, Transition.requestAuthorisation(null), "corr-1");
        assertThat(state()).isEqualTo(OrderStateV2.PENDING_AUTH);
        assertThat(limits.calls).isEmpty();
    }
}
