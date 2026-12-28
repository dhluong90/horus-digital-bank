package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

/**
 * Tells the customer that a payment of a repeating plan was not made (D-122): it never started, or it started on its day and did not go
 * through. A stop, a skip and a cancel are told when they are asked for, so a customer also learns of one that was not theirs. The payment
 * that then does not happen is not told again: a plan they stopped, a payment they cancelled or chose not to repeat, a first
 * payment they no longer wanted before they had confirmed it.
 */
public class PlanAlerts {

    private static final Set<OrderStateV2> NOT_SENT = Set.of(OrderStateV2.FAILED, OrderStateV2.REJECTED, OrderStateV2.EXPIRED, OrderStateV2.BLOCKED);
    /** The customer ended the payment: cancelled it, or answered "do not send it again" to the repeat warning. */
    private static final Set<String> ENDED_BY_CUSTOMER = Set.of("CANCELLED_BY_CUSTOMER", "SCHEDULE_CANCELLED", "DUPLICATE_DECLINED");

    private final StandingInstructionStore plans;
    private final AlertService alerts;
    private final MaskedPayees payees;
    private final BusinessCalendar calendar;
    private final Clock clock;
    private final ZoneId businessZone;

    public PlanAlerts(StandingInstructionStore plans, AlertService alerts, MaskedPayees payees, BusinessCalendar calendar, Clock clock,
                      ZoneId businessZone) {
        this.plans = plans;
        this.alerts = alerts;
        this.payees = payees;
        this.calendar = calendar;
        this.clock = clock;
        this.businessZone = businessZone;
    }

    /** The plan was stopped on request. Call inside the transaction of the stop. */
    void stopped(StandingInstruction plan, String correlationId) {
        alerts.planStopped(plan, payeeOf(plan), clock.instant(), correlationId);
    }

    /** One occurrence was skipped on request. Call inside the transaction of the skip. */
    void skipped(StandingInstruction plan, int occurrence, String correlationId) {
        alerts.planPaymentSkipped(plan, occurrence, dueOn(plan, occurrence), payeeOf(plan), clock.instant(), correlationId);
    }

    /** A scheduled payment was cancelled on request. Call inside the transaction of the cancel. */
    void cancelled(PaymentOrderV2 order, String correlationId) {
        alerts.scheduledPaymentCancelled(order, clock.instant(), correlationId);
    }

    /** The occurrence will never be paid. {@code plan} is the plan after it. Call inside the transaction that records it. */
    void missed(StandingInstruction plan, int occurrence, String correlationId) {
        if (plan.status() != StandingInstruction.Status.STOPPED) { // only the customer stops a plan
            tell(plan, occurrence, null, correlationId);
        }
    }

    /** An order changed its state. Call inside the transaction of the change. */
    void orderChanged(PaymentOrderV2 order, OrderStateV2 previous, String correlationId) {
        if (!mayTell(order, previous)) {
            return;
        }
        plans.linkOf(order.tenantId(), order.paymentId())
                .ifPresent(link -> plans.find(order.tenantId(), link.standingInstructionId())
                        .filter(plan -> tellsFailure(order, previous, plan, link.occurrence()))
                        .ifPresent(plan -> tell(plan, link.occurrence(), order, correlationId)));
    }

    /**
     * The system ends the plan because nobody confirmed its first payment. Told once: not when the alert of that payment has said so. Call
     * after {@link #orderChanged}, inside the same transaction and with the plan as it was before it ended.
     */
    void notSetUp(StandingInstruction plan, PaymentOrderV2 first, OrderStateV2 previous, String correlationId) {
        if (!tellsFailure(first, previous, plan, 1)) {
            alerts.planNotSetUp(plan, first, payeeOf(plan), clock.instant(), correlationId);
        }
    }

    private boolean mayTell(PaymentOrderV2 order, OrderStateV2 previous) {
        return NOT_SENT.contains(order.status()) && previous != OrderStateV2.SCHEDULED
                && (order.reasonCode() == null || !ENDED_BY_CUSTOMER.contains(order.reasonCode())) && !endedBeforeItsDay(order);
    }

    /** Whether the end of this order raises the alert of a payment that was not sent. */
    private boolean tellsFailure(PaymentOrderV2 order, OrderStateV2 previous, StandingInstruction plan, int occurrence) {
        return mayTell(order, previous)
                // The first payment of a plan that starts today is on the customer's screen as it is made.
                && (occurrence > 1 || madeForALaterDay(order))
                && (previous != OrderStateV2.PENDING_AUTH || !givenUpUnconfirmed(plan, occurrence));
    }

    /** On its own day the first payment still waits for the customer's code, and the customer stopped the plan or asked to skip it (#740). */
    private boolean givenUpUnconfirmed(StandingInstruction plan, int occurrence) {
        return occurrence == 1 && (plan.status() == StandingInstruction.Status.STOPPED || plans.audited(plan.tenantId(), plan.instructionId(),
                StandingInstructionService.SKIP_ASKED_AFTER_START, "occurrence 1"));
    }

    /** It was not due yet: the customer stopped or skipped it, or never confirmed it. */
    private boolean endedBeforeItsDay(PaymentOrderV2 order) {
        return order.requestedExecutionDate() != null
                && order.requestedExecutionDate().isAfter(clock.instant().atZone(businessZone).toLocalDate());
    }

    private boolean madeForALaterDay(PaymentOrderV2 order) {
        return order.requestedExecutionDate() != null
                && order.requestedExecutionDate().isAfter(order.createdAt().atZone(businessZone).toLocalDate());
    }

    private void tell(StandingInstruction plan, int occurrence, PaymentOrderV2 failed, String correlationId) {
        AlertService.PlanAfter after = AlertService.PlanAfter.GOES_ON;
        if (plan.status() == StandingInstruction.Status.COMPLETED && occurrence == plan.nextOccurrence() - 1) {
            after = AlertService.PlanAfter.NONE_LEFT;
        } else if (occurrence == 1 && plan.active() && failed != null && OrderV2Service.neverApproved(failed)) {
            after = AlertService.PlanAfter.NOT_SET_UP; // the plan is stopped next, in the same transaction
        }
        alerts.planPaymentNotMade(plan, occurrence, dueOn(plan, occurrence), failed, payeeOf(plan), after, clock.instant(), correlationId);
    }

    private LocalDate dueOn(StandingInstruction plan, int occurrence) {
        return calendar.roll(plan.recurrence().dateOf(plan.firstDate(), occurrence), plan.recurrence().rule());
    }

    /** The plan's first payment always exists and names the payee the way every alert does. */
    private String payeeOf(StandingInstruction plan) {
        return plans.orderOf(plan.tenantId(), plan.instructionId(), 1).map(first -> payees.of(plan.tenantId(), first)).orElse(null);
    }
}
