package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps.Next;
import com.horus.bap.paymentprocess.application.port.in.ReviewSteps;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import java.util.Map;

/** The steps of {@code payment-order} between a hold for a check and the rest of the payment (#674). */
public final class ReviewProcessSteps {

    /** The second pass of the checks: its own idempotency keys, and accounts read again without confirming the payee a second time. */
    private static final int SECOND_PASS = 2;
    private static final String RECHECK = "RECHECK";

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

    /** The last check before the customer is asked and before the payment is sent (#716); its answer has the shape of {@link #stops}. */
    public static ServiceAdapter beforeSending(ReviewSteps steps) {
        return new OrderV2ProcessSteps.Remote("payments.checkBeforeSending", call -> {
            Map<String, Object> in = call.inputs();
            String type = text(in, "paymentType");
            String limitType = text(in, "limitType");
            Money amount = Money.ofMinor(text(in, "currency"), Long.parseLong(text(in, "amountMinor")));
            String code = steps.stopBeforeSending(TenantGuard.of(call), new ReviewSteps.Outgoing(text(in, "paymentId"), text(in, "customerId"),
                    type, text(in, "proxyLookupId"), limitType == null ? type : limitType, amount, text(in, "limitChannel"),
                    Boolean.parseBoolean(text(in, "asking")))).orElse("");
            return AdapterResult.completed(Map.of("stopped", !code.isEmpty(), "reasonCode", code));
        });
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
