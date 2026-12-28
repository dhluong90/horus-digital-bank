package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.AlertStore;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.PaymentAlert;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import com.horus.bap.payments.domain.model.v2.StandingInstruction.Status;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** D-122: Satish hears that a payment of his plan was not made, in plain words, and never about what he did himself. */
class PlanAlertsTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2027-03-10T02:00:00Z");

    final StandingInstructionStore plans = mock(StandingInstructionStore.class);
    final MaskedPayees payees = mock(MaskedPayees.class);
    final BusinessCalendar calendar = mock(BusinessCalendar.class);
    final Recurrence monthly = mock(Recurrence.class);
    final List<PaymentAlert> told = new ArrayList<>();
    PlanAlerts alerts;

    @BeforeEach
    void setUp() {
        AlertStore store = mock(AlertStore.class);
        when(store.insert(any())).thenAnswer(i -> told.stream().noneMatch(a -> a.alertId().equals(i.<PaymentAlert>getArgument(0).alertId()))
                && told.add(i.getArgument(0)));
        M4Properties.Alerts wording = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("payments.alerts", M4Properties.Alerts.class);
        when(monthly.dateOf(any(), anyInt())).thenReturn(LocalDate.of(2027, 2, 28));
        when(calendar.roll(eq(LocalDate.of(2027, 2, 28)), any())).thenReturn(LocalDate.of(2027, 3, 1));
        when(plans.orderOf(T, "si_1", 1)).thenReturn(Optional.of("pmt_1"));
        when(payees.of(T, "pmt_1")).thenReturn("Tan W*** M***");
        alerts = new PlanAlerts(plans, new AlertService(store, mock(M4Events.class), wording, payees), payees, calendar,
                Clock.fixed(NOW, ZoneOffset.UTC), ZoneId.of("Asia/Singapore"));
    }

    StandingInstruction plan(Status status, int next) {
        return new StandingInstruction(T, "si_1", "C-1001", "FAST", "ACC-1", Money.ofMinor("SGD", 50_000), Map.of(), null, null, monthly,
                LocalDate.of(2026, 12, 28), status, next, null, NOW, NOW);
    }

    PaymentOrderV2 order(OrderStateV2 status, String reason, int occurrence, LocalDate day) {
        PaymentOrderV2 o = mock(PaymentOrderV2.class);
        when(o.tenantId()).thenReturn(T);
        when(o.paymentId()).thenReturn("pmt_" + occurrence);
        when(o.status()).thenReturn(status);
        when(o.reasonCode()).thenReturn(reason);
        when(o.amount()).thenReturn(Money.ofMinor("SGD", 10_000));
        when(o.createdAt()).thenReturn(Instant.parse("2027-02-28T17:00:00Z")); // 1 March in Singapore
        when(o.requestedExecutionDate()).thenReturn(day);
        when(plans.linkOf(T, "pmt_" + occurrence)).thenReturn(Optional.of(new OrderV2UseCase.Schedule(null, "si_1", occurrence)));
        StandingInstruction plan = plan(Status.ACTIVE, occurrence + 1);
        when(plans.find(T, "si_1")).thenReturn(Optional.of(plan));
        return o;
    }

    @Test
    void aMissedPaymentIsToldOnceWithTheMaskedPayeeAndTheDayItWasDue() {
        alerts.missed(plan(Status.ACTIVE, 4), 3, "c");
        alerts.missed(plan(Status.ACTIVE, 4), 3, "c");

        assertThat(told).singleElement().satisfies(a -> {
            assertThat(a.tenantId()).isEqualTo(T);
            assertThat(a.kind()).isEqualTo(PaymentAlert.Kind.PLAN_PAYMENT_MISSED);
            assertThat(a.kind().contractKind()).isEqualTo("PAYMENT_RETURNED");
            assertThat(a.kind().topic()).isEqualTo("PLAN_PAYMENT_MISSED");
            assertThat(a.amount()).isNull(); // in the words only: an app that does not know the topic must not show it as money received
            assertThat(a.title()).isEqualTo("We did not make a repeating payment");
            assertThat(a.body()).isEqualTo("S$500.00 to Tan W*** M*** was due on 1 Mar 2027. Nothing was sent. "
                    + "If you still want to pay it, make the payment yourself.");
        });
    }

    @Test
    void theLastPaymentOfAPlanSaysSoAndAPlanTheCustomerStoppedSaysNothing() {
        alerts.missed(plan(Status.STOPPED, 4), 3, "c");
        assertThat(told).isEmpty();
        alerts.missed(plan(Status.COMPLETED, 4), 3, "c");
        assertThat(told).singleElement().satisfies(a -> assertThat(a.body()).endsWith("No more payments are left in this plan."));
    }

    @Test
    void aPaymentThatDidNotGoThroughLinksToThePaymentAndNeverNamesTheReason() {
        alerts.orderChanged(order(OrderStateV2.BLOCKED, "PAYMENT_BLOCKED", 2, null), OrderStateV2.INITIATED, "c");
        assertThat(told).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo(PaymentAlert.Kind.PLAN_PAYMENT_FAILED);
            assertThat(a.paymentId()).isEqualTo("pmt_2");
            assertThat(a.reasonCode()).isNull();
            assertThat(a.title() + a.body()).doesNotContainIgnoringCase("block");
            assertThat(a.body()).startsWith("S$100.00 to "); // the payment's own amount, not the S$500.00 the plan has now
            assertThat(a.amount()).isEqualTo(Money.ofMinor("SGD", 10_000));
        });
    }

    @Test
    void theCustomersOwnAnswersAndPaymentsOnTheirScreenAreNotToldAgain() {
        LocalDate today = LocalDate.of(2027, 3, 1);
        alerts.orderChanged(order(OrderStateV2.REJECTED, "SCHEDULE_CANCELLED", 1, today.plusDays(2)), OrderStateV2.SCHEDULED, "c");
        alerts.orderChanged(order(OrderStateV2.REJECTED, "DUPLICATE_DECLINED", 2, today), OrderStateV2.INITIATED, "c");
        alerts.orderChanged(order(OrderStateV2.FAILED, "HUB", 1, today), OrderStateV2.AUTHORISED, "c"); // started today, on the screen
        alerts.orderChanged(order(OrderStateV2.REJECTED, "SCHEDULE_CANCELLED", 1, today), OrderStateV2.PENDING_AUTH, "c");
        alerts.orderChanged(order(OrderStateV2.REJECTED, "CANCELLED_BY_CUSTOMER", 1, today), OrderStateV2.PENDING_AUTH, "c");
        // Asked before its day and stopped, skipped or never confirmed: the day (12 March) is still to come.
        alerts.orderChanged(order(OrderStateV2.EXPIRED, null, 1, LocalDate.of(2027, 3, 12)), OrderStateV2.PENDING_AUTH, "c");
        alerts.orderChanged(order(OrderStateV2.SETTLED, null, 2, today), OrderStateV2.ROUTED, "c");
        assertThat(told).isEmpty();

        alerts.orderChanged(order(OrderStateV2.FAILED, "HUB", 1, today.plusDays(2)), OrderStateV2.AUTHORISED, "c"); // set for a later day
        assertThat(told).hasSize(1);
    }

    @Test
    void aStopASkipAndACancelAreEachToldOnceWithoutAnAmountOfMoney() {
        StandingInstruction stopped = plan(Status.STOPPED, 4);
        alerts.stopped(stopped, "c");
        alerts.stopped(stopped, "c");
        alerts.skipped(plan(Status.ACTIVE, 4), 3, "c");
        PaymentOrderV2 order = order(OrderStateV2.REJECTED, "CANCELLED_BY_CUSTOMER", 1, LocalDate.of(2027, 3, 12));
        alerts.orderChanged(order, OrderStateV2.SCHEDULED, "c"); // the change of state itself tells nothing
        alerts.cancelled(order, "c");

        assertThat(told).extracting(a -> a.kind().topic() + "|" + a.title() + "|" + a.body()).containsExactly(
                "PLAN_STOPPED|A repeating payment was stopped|S$500.00 to Tan W*** M*** will not be sent any more. If this was not you, contact us.",
                "PLAN_PAYMENT_SKIPPED|A repeating payment was skipped|S$500.00 to Tan W*** M***, due on 1 Mar 2027, will not be sent. If this was not you, contact us.",
                "SCHEDULED_PAYMENT_CANCELLED|A scheduled payment was cancelled|S$100.00 to Tan W*** M***, due on 12 Mar 2027, will not be sent. "
                        + "If this was not you, contact us.");
        alerts.skipped(plan(Status.COMPLETED, 5), 4, "c");
        assertThat(told.get(3).body()).endsWith(", due on 1 Mar 2027, will not be sent. No more payments are left in this plan. "
                + "If this was not you, contact us.");
        assertThat(told).allSatisfy(a -> {
            assertThat(a.amount()).isNull();
            assertThat(a.kind().contractKind()).isEqualTo("PAYMENT_RETURNED");
        });
    }

    /** Not confirmed in time, too many wrong codes (both end as EXPIRED here), or a device that is too new: the plan ends with its first payment. */
    @Test
    void aFirstPaymentNobodyConfirmedSaysThatThePlanWasNotSetUp() {
        LocalDate later = LocalDate.of(2027, 3, 1);
        for (PaymentOrderV2 o : List.of(order(OrderStateV2.EXPIRED, null, 1, later), order(OrderStateV2.REJECTED, "COOLING_OFF_ACTIVE", 1, later))) {
            when(o.createdAt()).thenReturn(Instant.parse("2027-02-20T02:00:00Z"));
            told.clear();
            alerts.orderChanged(o, OrderStateV2.PENDING_AUTH, "c");
            assertThat(told).singleElement().satisfies(a -> assertThat(a.body()).isEqualTo("S$100.00 to Tan W*** M*** was due on 1 Mar 2027. "
                    + "Nothing was sent. This repeating payment was not set up. No later payments will be sent. "
                    + "If you still want to pay it, make the payment yourself."));
        }
    }

    /** Another refusal of the first payment, or a later payment not confirmed, leaves the plan running. */
    @Test
    void aPlanThatGoesOnIsNotSaidToHaveEnded() {
        LocalDate later = LocalDate.of(2027, 3, 1);
        PaymentOrderV2 refused = order(OrderStateV2.REJECTED, "LIMIT_EXCEEDED", 1, later);
        when(refused.createdAt()).thenReturn(Instant.parse("2027-02-20T02:00:00Z"));
        alerts.orderChanged(refused, OrderStateV2.INITIATED, "c");
        alerts.orderChanged(order(OrderStateV2.EXPIRED, null, 2, later), OrderStateV2.PENDING_AUTH, "c");
        assertThat(told).hasSize(2).allSatisfy(a -> assertThat(a.body()).doesNotContain("not set up"));
    }

    /** #774: the payment ended before its day, or started today, or only a skip was asked: no other alert says that the plan is gone. */
    @Test
    void aPlanThatEndsUnconfirmedIsToldOnceWhenNoOtherAlertSaysIt() {
        LocalDate today = LocalDate.of(2027, 3, 1);
        PaymentOrderV2 before = order(OrderStateV2.EXPIRED, null, 1, LocalDate.of(2027, 3, 12));
        PaymentOrderV2 sameDay = order(OrderStateV2.EXPIRED, null, 1, today);
        PaymentOrderV2 tooNew = order(OrderStateV2.REJECTED, "COOLING_OFF_ACTIVE", 1, today);
        for (PaymentOrderV2 o : List.of(before, sameDay, tooNew)) {
            told.clear();
            ends(o);
            ends(o);
            assertNotSetUp();
        }
    }

    @Test
    void aFirstPaymentThatRunsOutAfterASkipWasAskedSaysThatThePlanWasNotSetUp() {
        PaymentOrderV2 onItsDay = order(OrderStateV2.EXPIRED, null, 1, LocalDate.of(2027, 3, 1));
        when(onItsDay.createdAt()).thenReturn(Instant.parse("2027-02-20T02:00:00Z"));
        when(plans.audited(T, "si_1", StandingInstructionService.SKIP_ASKED_AFTER_START, "occurrence 1")).thenReturn(true);
        ends(onItsDay);
        assertNotSetUp();
    }

    @Test
    void thePaymentsOwnAlertThatSaysItIsNotFollowedByASecondOne() {
        PaymentOrderV2 onItsDay = order(OrderStateV2.EXPIRED, null, 1, LocalDate.of(2027, 3, 1));
        when(onItsDay.createdAt()).thenReturn(Instant.parse("2027-02-20T02:00:00Z"));
        ends(onItsDay);
        assertThat(told).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo(PaymentAlert.Kind.PLAN_PAYMENT_FAILED);
            assertThat(a.body()).contains("This repeating payment was not set up.");
        });
    }

    /** What the order service does when the first payment of an active plan ends unconfirmed. */
    private void ends(PaymentOrderV2 first) {
        alerts.orderChanged(first, OrderStateV2.PENDING_AUTH, "c");
        alerts.notSetUp(plan(Status.ACTIVE, 2), first, OrderStateV2.PENDING_AUTH, "c");
    }

    private void assertNotSetUp() {
        assertThat(told).singleElement().satisfies(a -> {
            assertThat(a.kind().topic()).isEqualTo("PLAN_NOT_SET_UP");
            assertThat(a.kind().contractKind()).isEqualTo("PAYMENT_RETURNED");
            assertThat(a.amount()).isNull();
            assertThat(a.title()).isEqualTo("A repeating payment was not set up");
            assertThat(a.body()).isEqualTo("S$100.00 to Tan W*** M*** was not confirmed. Nothing was sent. No later payments will be sent. "
                    + "If you still want this plan, set it up again.");
        });
    }
}
