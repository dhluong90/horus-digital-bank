package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScamSteps;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The scam stage and the call-back hold steps of {@code payment-order} (#304). Remote steps: they call the fraud adapter and payments, so
 * they run outside any database transaction, and an engine retry repeats the same request.
 */
public final class ScamProcessSteps {

    /** The hold states after which the payment does not go on; payments has already released the limit reservation. */
    static final List<String> ENDED = List.of("CANCELLED", "EXPIRED");

    private ScamProcessSteps() {
    }

    /** The facts the scam rule sets read; the points are never added here. */
    public static ServiceAdapter facts(ScamSteps steps) {
        return new OrderV2ProcessSteps.Remote("scam.facts", call -> {
            Map<String, Object> in = call.inputs();
            boolean newPayee = text(in, "payeeId") == null || Boolean.TRUE.equals(in.get("payeeNew"));
            String country = text(in, "creditorCountry");
            if ("OVERSEAS".equals(text(in, "creditorKind")) && (country == null || text(in, "creditorName") == null)) {
                // An overseas payment is assessed by the beneficiary's name and country; without them there is nothing to assess (fail closed).
                return new AdapterResult.Failed("OVERSEAS_CREDITOR_MISSING", "the overseas beneficiary of the case cannot be read", false);
            }
            ScamSteps.Facts f = steps.facts(ProcessStepSupport.tenantId(call), text(in, "paymentId"), text(in, "customerId"),
                    text(in, "deviceId"), text(in, "paymentType"), newPayee, text(in, "creditorAccountId"),
                    country == null ? text(in, "bankCode") : text(in, "creditorBank"), text(in, "creditorName"), country,
                    Money.ofMinor(text(in, "currency"), ((Number) in.get("amountMinor")).longValue()));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("enabled", f.enabled());
            out.put("ownAccount", f.ownAccount());
            out.put("newPayee", f.newPayee());
            out.put("deviceAgeHours", f.deviceAgeHours());
            out.put("velocityCount24h", f.velocityCount24h());
            out.put("payeeRiskScore", f.payeeRiskScore());
            out.put("muleListed", f.muleListed());
            out.put("warnScore", f.warnScore());
            out.put("holdScore", f.holdScore());
            out.put("at", f.at().toString());
            return AdapterResult.completed(out);
        });
    }

    /** Opens the hold at payments with the points and signal codes the rule sets gave; those stay on the operator side. */
    public static ServiceAdapter openHold(ScamSteps steps) {
        return new OrderV2ProcessSteps.Remote("scam.openHold", call -> {
            Map<String, Object> in = call.inputs();
            Number points = in.get("points") instanceof Number n ? n : 0;
            List<String> signals = new ArrayList<>();
            if (in.get("signals") instanceof List<?> l) {
                l.forEach(s -> {
                    if (s != null && !"NONE".equals(s.toString())) {
                        signals.add(s.toString());
                    }
                });
            }
            Hold hold = steps.openHold(ProcessStepSupport.tenantId(call), text(in, "paymentId"), text(in, "customerId"),
                    text(in, "reservationId"), Money.ofMinor(text(in, "currency"), ((Number) in.get("amountMinor")).longValue()),
                    points.intValue(), signals, java.time.Instant.parse(text(in, "heldAt")));
            return AdapterResult.completed(state(hold));
        });
    }

    /** One look at the hold; payments expires it when its time has passed. */
    public static ServiceAdapter settleHold(ScamSteps steps) {
        return new OrderV2ProcessSteps.Remote("scam.settleHold", call -> AdapterResult.completed(
                state(steps.settleHold(ProcessStepSupport.tenantId(call), text(call.inputs(), "paymentId")))));
    }

    private static Map<String, Object> state(Hold hold) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", hold.status());
        out.put("callBackBy", hold.callBackBy().toString());
        out.put("holdExpiresAt", hold.holdExpiresAt().toString());
        // The engine has no "or" in a flow condition, so one flag says the payment does not go on.
        out.put("ended", ENDED.contains(hold.status()));
        return out;
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }
}
