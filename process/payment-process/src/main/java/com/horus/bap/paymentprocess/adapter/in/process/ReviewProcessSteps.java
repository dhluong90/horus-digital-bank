package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps.Next;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** The steps of {@code payment-order} between a hold for a check and the rest of the payment (#674). */
public final class ReviewProcessSteps {

    /** The second pass of the checks: its own idempotency keys, and accounts read again without confirming the payee a second time. */
    private static final int SECOND_PASS = 2;
    private static final String RECHECK = "RECHECK";
    private static final String LIMIT_EXCEEDED = "LIMIT_EXCEEDED";

    private ReviewProcessSteps() {
    }

    public static ServiceAdapter look(ReviewSteps steps) {
        return new OrderV2ProcessSteps.Remote("payments.readReview", call -> AdapterResult.completed(result(
                steps.look(TenantGuard.of(call), text(call.inputs(), "paymentId")))));
    }

    public static ServiceAdapter expire(ReviewSteps steps) {
        return new OrderV2ProcessSteps.Remote("payments.endUndecidedReview", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            String key = StepKey.fromInputs(call.inputs(), paymentId, "payment-order", "review-expiry").value();
            return AdapterResult.completed(result(steps.expire(TenantGuard.of(call), key, paymentId)));
        });
    }

    /** Refused stops carry the code as their message, as a refusal at creation does: the channel has its own words for each code. */
    public static ServiceAdapter stops(ReviewSteps steps) {
        return new OrderV2ProcessSteps.Remote("payments.checkStops", call -> {
            Map<String, Object> in = call.inputs();
            String code = steps.stop(TenantGuard.of(call), text(in, "customerId"), text(in, "paymentType"), text(in, "proxyLookupId"))
                    .orElse("");
            return AdapterResult.completed(Map.of("stopped", !code.isEmpty(), "reasonCode", code));
        });
    }

    /**
     * The part of the last check that payments answers (#716). It also gives {@code pay-limits} its figures: what was counted up to this
     * payment, and the overseas totals as they are set now.
     *
     * @param overseas the overseas daily totals of a tenant, by the name of the rule's input
     */
    public static ServiceAdapter beforeSending(ReviewSteps steps, Function<String, Map<String, Money>> overseas) {
        return new OrderV2ProcessSteps.Remote("payments.checkBeforeSending", call -> {
            Map<String, Object> in = call.inputs();
            String tenant = TenantGuard.of(call);
            ReviewSteps.LastCheck check = steps.lastCheck(tenant, new ReviewSteps.Outgoing(text(in, "paymentId"), text(in, "customerId"),
                    text(in, "paymentType"), text(in, "proxyLookupId"), text(in, "limitReservationId"), text(in, "limitChannel"),
                    Boolean.parseBoolean(text(in, "asking"))));
            Map<String, Object> out = stopped(check.reasonCode(), check.repair());
            if (check.countedToday() != null) {
                out.put("countedToday", engineMoney(check.countedToday()));
            }
            overseas.apply(tenant).forEach((name, total) -> out.put(name, engineMoney(total)));
            return AdapterResult.completed(out);
        });
    }

    /** The last check ends with a stop. A missing reason never means that the payment may go. */
    public static ServiceTaskHandler lastCheckStopped() {
        return new OrderV2ProcessSteps.Local("payments.lastCheckStopped", call -> {
            TenantGuard.of(call);
            String code = text(call.inputs(), "reasonCode");
            return HandlerResult.completed(stopped(code == null ? text(call.inputs(), "otherwise") : code,
                    Boolean.parseBoolean(text(call.inputs(), "repair"))));
        });
    }

    /**
     * Compares the payment with the figures {@code pay-limits} gives now, as the reservation did at the start: the day up to and including
     * this payment with the daily limit, the payment with the limit for one payment.
     */
    public static ServiceTaskHandler withinRuleLimits() {
        return new OrderV2ProcessSteps.Local("payments.withinRuleLimits", call -> {
            TenantGuard.of(call);
            Map<String, Object> in = call.inputs();
            Money amount = required(in, "amount");
            Money perPayment = OrderV2ProcessSteps.money(in, "perTxnLimit");
            String code = null;
            if (!"ALLOW".equals(text(in, "outcome"))) {
                String ruled = text(in, "reasonCode");
                code = ruled == null ? LIMIT_EXCEEDED : ruled;
            } else if (perPayment != null && amount.compareTo(perPayment) > 0) {
                code = LimitRefusal.PER_PAYMENT;
            } else if (required(in, "countedToday").compareTo(required(in, "dailyLimit")) > 0) {
                code = LIMIT_EXCEEDED;
            }
            return HandlerResult.completed(stopped(code, false));
        });
    }

    private static Money required(Map<String, Object> in, String name) {
        Money value = OrderV2ProcessSteps.money(in, name);
        if (value == null) {
            throw new IllegalStateException(name + " is missing, so the limits cannot be compared");
        }
        return value;
    }

    private static Map<String, Object> stopped(String code, boolean repair) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stopped", code != null || repair);
        out.put("reasonCode", code == null ? "" : code);
        out.put("repair", repair);
        return out;
    }

    private static io.github.dhluong90.bpm.expr.api.Money engineMoney(Money m) {
        return io.github.dhluong90.bpm.expr.api.Money.ofMinor(m.currency().getCurrencyCode(), m.minorUnits());
    }

    /** Every variable the flow reads is in every answer. */
    private static Map<String, Object> result(Next next) {
        boolean released = next == Next.RELEASED;
        return Map.of("action", next.name(), "released", released, "occurrence", released ? SECOND_PASS : 1,
                "scope", released ? RECHECK : "FULL");
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }
}
