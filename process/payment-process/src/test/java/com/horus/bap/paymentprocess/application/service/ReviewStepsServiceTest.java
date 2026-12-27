package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps.Next;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.SendCheck;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NameCheck;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** What the process does next with a payment held for a check (#674). The hold of these orders ends at 10:00. */
class ReviewStepsServiceTest {

    static final Instant END = Instant.parse("2026-12-27T10:00:00Z");
    static final String ID = "pmt_1";

    /** A port that answers the calls of one test; any other call fails it. */
    @SuppressWarnings("unchecked")
    private static <T> T only(Class<T> port, String method, Function<Object[], Object> answer) {
        return (T) Proxy.newProxyInstance(port.getClassLoader(), new Class<?>[] {port}, (p, m, args) -> {
            if (!m.getName().equals(method)) {
                throw new AssertionError("unexpected call " + m.getName());
            }
            return answer.apply(args);
        });
    }

    private static Order order(String status, Instant holdEndsAt) {
        return new Order(ID, status, false, null, null, null, null, null, null, null, holdEndsAt);
    }

    private static ReviewStepsService at(Instant now, OrdersV2Gateway orders, Optional<String> stop, PaymentsGateway payments) {
        return new ReviewStepsService(orders, (tenant, party, type) -> stop, new NameCheckValidity(payments), Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(5));
    }

    private static Next look(Instant now, Order order) {
        return at(now, only(OrdersV2Gateway.class, "get", a -> order), Optional.empty(), only(PaymentsGateway.class, "none", a -> null))
                .look("bank-a", ID);
    }

    private static Next expire(Function<Object[], Object> answer) {
        return at(END, only(OrdersV2Gateway.class, "endUndecided", answer), Optional.empty(), only(PaymentsGateway.class, "none", a -> null))
                .expire("bank-a", "key-1", ID);
    }

    @Test
    void theStateOfTheOrderDecides() {
        assertThat(look(END, order("VALIDATED", null))).isEqualTo(Next.RELEASED);
        assertThat(look(END, order("BLOCKED", null))).isEqualTo(Next.REFUSED);
        assertThat(look(END, order("REJECTED", null))).isEqualTo(Next.REPAIR);
    }

    @Test
    void aHeldOrderWaitsUpToButNotIncludingTheEndPaymentsGave() {
        assertThat(look(END.minusMillis(1), order("PENDING_REVIEW", END))).isEqualTo(Next.WAIT);
        assertThat(look(END, order("PENDING_REVIEW", END))).isEqualTo(Next.EXPIRE);
    }

    @Test
    void aHeldOrderWithoutAnEndWaitsForTheDecision() {
        assertThat(look(END.plusSeconds(1_000_000), order("PENDING_REVIEW", null))).isEqualTo(Next.WAIT);
    }

    @Test
    void anOutageOfPaymentsOnlyMeansLookingAgain() {
        Function<Object[], Object> down = a -> {
            throw new DownstreamUnavailableException("payments is down", null);
        };
        var steps = at(END, only(OrdersV2Gateway.class, "get", down), Optional.empty(), only(PaymentsGateway.class, "none", a -> null));
        assertThat(steps.look("bank-a", ID)).isEqualTo(Next.WAIT);
        assertThat(expire(down)).isEqualTo(Next.WAIT);
    }

    @Test
    void anUndecidedOrderIsEndedAsRefusedAndAConflictMeansLookingAgain() {
        assertThat(expire(a -> {
            assertThat(a).containsExactly("bank-a", "key-1", ID, "NOT_DECIDED_IN_TIME");
            return new OrdersV2Gateway.Done(order("BLOCKED", null));
        })).isEqualTo(Next.REFUSED);
        assertThat(expire(a -> new OrdersV2Gateway.Refused(new OrdersV2Gateway.Refusal("PAYMENT_STATE_CONFLICT", "decided first"))))
                .isEqualTo(Next.WAIT);
    }

    private static Optional<String> stop(Optional<String> bankStop, String lookupId, Optional<NameCheck> lookup) {
        return at(END, only(OrdersV2Gateway.class, "none", a -> null), bankStop, only(PaymentsGateway.class, "nameCheck", a -> lookup))
                .stop("bank-a", "C-1001", "SG_P2P", lookupId);
    }

    private static Optional<NameCheck> lookupUntil(Instant expiresAt) {
        return Optional.of(new NameCheck(expiresAt, null));
    }

    @Test
    void aStopOfTheBankComesBeforeTheNameCheckAndALapsedOrUnknownNameCheckStopsToo() {
        assertThat(stop(Optional.of("PAYMENT_TYPE_SUSPENDED"), "pxl_1", Optional.empty())).contains("PAYMENT_TYPE_SUSPENDED");
        assertThat(stop(Optional.empty(), null, Optional.empty())).isEmpty();
        assertThat(stop(Optional.empty(), "pxl_1", lookupUntil(END.plusSeconds(1)))).isEmpty();
        assertThat(stop(Optional.empty(), "pxl_1", lookupUntil(END))).contains("PROXY_LOOKUP_EXPIRED");
        assertThat(stop(Optional.empty(), "pxl_1", lookupUntil(null))).contains("PROXY_LOOKUP_EXPIRED");
        assertThat(stop(Optional.empty(), "pxl_1", Optional.empty())).contains("PROXY_LOOKUP_EXPIRED");
    }

    /** #701: payments decides whether the check is renewed; the end of the old check then no longer matters, either way. */
    @Test
    void aCheckThatIsRenewedNeverStopsAndOneThatCannotBeAlwaysDoes() {
        assertThat(stop(Optional.empty(), "pxl_1", Optional.of(new NameCheck(END.minusSeconds(3600), true)))).isEmpty();
        assertThat(stop(Optional.empty(), "pxl_1", Optional.of(new NameCheck(END.plusSeconds(3600), false)))).contains("PROXY_LOOKUP_EXPIRED");
        assertThat(stop(Optional.of("PAYMENT_BLOCKED"), "pxl_1", Optional.of(new NameCheck(END, true)))).contains("PAYMENT_BLOCKED");
    }

    /** SGD 250.00 of Tan Wei Ming, SGD 800.00 counted with it that day, as the check before sending finds it. */
    private static Optional<String> beforeSending(Optional<String> bankStop, Instant rateEnd, String limitCode, boolean asking) {
        return Optional.ofNullable(last(bankStop, asking, a -> {
            assertThat(a).containsExactly("bank-a", ID, "lim_1", "PWA");
            return Optional.of(new SendCheck(limitCode == null, limitCode, sgd(80_000), rateEnd));
        }).reasonCode());
    }

    private static ReviewSteps.LastCheck last(Optional<String> bankStop, boolean asking, Function<Object[], Object> payments) {
        return at(END, only(OrdersV2Gateway.class, "checkBeforeSending", payments), bankStop, only(PaymentsGateway.class, "none", a -> null))
                .lastCheck("bank-a", new ReviewSteps.Outgoing(ID, "C-1001", "SG_P2P", null, "lim_1", "PWA", asking));
    }

    private static Money sgd(long cents) {
        return Money.ofMinor("SGD", cents);
    }

    @Test
    void aBlockPlacedDuringTheWaitStopsThePayment() {
        assertThat(beforeSending(Optional.of("PAYMENT_BLOCKED"), null, null, false)).contains("PAYMENT_BLOCKED");
        assertThat(beforeSending(Optional.empty(), null, null, false)).isEmpty();
    }

    @Test
    void aRateThatEndedStopsThePaymentAndTheCustomerIsOnlyAskedWhileThereIsTimeToSend() {
        assertThat(beforeSending(Optional.empty(), END, null, false)).contains("FX_QUOTE_EXPIRED");
        assertThat(beforeSending(Optional.empty(), END.plusSeconds(5), null, false)).isEmpty();
        assertThat(beforeSending(Optional.empty(), END.plusSeconds(5), null, true)).contains("FX_QUOTE_EXPIRED");
        assertThat(beforeSending(Optional.empty(), END.plusSeconds(6), null, true)).isEmpty();
    }

    @Test
    void theAnswerOfPaymentsAboutTheLimitsDecidesAndTheCountedAmountGoesOnToTheRule() {
        assertThat(beforeSending(Optional.empty(), null, "LIMIT_EXCEEDED", false)).contains("LIMIT_EXCEEDED");
        assertThat(beforeSending(Optional.empty(), null, "PER_PAYMENT_LIMIT_EXCEEDED", true)).contains("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(last(Optional.empty(), false, a -> Optional.of(new SendCheck(false, null, sgd(80_000), null))).reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(last(Optional.empty(), false, a -> Optional.of(new SendCheck(true, null, sgd(80_000), null))).countedToday()).isEqualTo(sgd(80_000));
    }

    @Test
    void paymentsThatCannotSayAreAskedAgainAndNeverMeanYes() {
        assertThatThrownBy(() -> last(Optional.empty(), false, a -> {
            throw new DownstreamUnavailableException("payments is down", null);
        })).isInstanceOf(DownstreamUnavailableException.class);
    }
}
