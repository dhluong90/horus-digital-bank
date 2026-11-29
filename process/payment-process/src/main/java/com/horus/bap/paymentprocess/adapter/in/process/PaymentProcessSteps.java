package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.HoldResult;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Order;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.springframework.web.client.RestClientResponseException;

/**
 * Connects the steps of the {@code payment-order} process to the application. Remote steps run outside any database
 * transaction and carry the engine's idempotency key to the downstream call. A refusal is returned as data for the
 * process to route on; only a technical failure is reported as a failure, which the engine retries and then raises as an
 * incident.
 */
public final class PaymentProcessSteps {

    private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog(PaymentProcessSteps.class);

    private PaymentProcessSteps() {
    }

    private record Remote(String name, Function<AdapterCall, AdapterResult> body) implements ServiceAdapter {
        @Override
        public AdapterResult execute(AdapterCall call) {
            try {
                return body.apply(call);
            } catch (DownstreamUnavailableException e) {
                return new AdapterResult.Failed("DOWNSTREAM_UNAVAILABLE", e.getMessage(), true);
            } catch (RestClientResponseException e) {
                return new AdapterResult.Failed("DOWNSTREAM_REJECTED", name + " answered " + e.getStatusCode().value(), false);
            } catch (RuntimeException e) {
                LOG.error("Step " + name + " failed", e);
                return new AdapterResult.Failed("STEP_ERROR", e.getClass().getSimpleName(), false);
            }
        }
    }

    private record Local(String name, Function<ServiceCall, HandlerResult> body) implements ServiceTaskHandler {
        @Override
        public HandlerResult handle(ServiceCall call) {
            return body.apply(call);
        }
    }

    public static ServiceAdapter createOrder(PaymentSteps steps) {
        return new Remote("payments.createOrder", call -> {
            Map<String, Object> in = call.inputs();
            Money amount = Money.ofMinor(text(in, "currency"), number(in, "amountMinor"));
            Order o = steps.createOrder(tenantId(call), stepKey(call, "create", text(in, "paymentId")), new NewOrder(text(in, "paymentId"),
                    text(in, "paymentType"), text(in, "customerId"), text(in, "debtorAccountId"), text(in, "creditorAccountId"),
                    amount, text(in, "remittance"), text(in, "endToEndId"), text(in, "uetr")));
            // The rule set reads money as the engine's own money value, in minor units.
            var total = io.github.dhluong90.bpm.expr.api.Money.ofMinor(o.projectedDailyTotal().currency().getCurrencyCode(),
                    o.projectedDailyTotal().minorUnits());
            return AdapterResult.completed(Map.of("paymentId", o.paymentId(), "status", o.status(), "projectedDailyTotal", total));
        });
    }

    public static ServiceAdapter placeHold(PaymentSteps steps) {
        return new Remote("ledger.placeHold", call -> {
            Map<String, Object> in = call.inputs();
            HoldResult r = steps.placeHold(tenantId(call), stepKey(call, "place-hold", text(in, "paymentId")), text(in, "paymentId"),
                    text(in, "debtorAccountId"), Money.ofMinor(text(in, "currency"), number(in, "amountMinor")));
            return switch (r) {
                case HoldResult.Held h -> AdapterResult.completed(Map.of("outcome", "HELD", "holdId", h.holdId()));
                case HoldResult.Refused f -> AdapterResult.completed(
                        Map.of("outcome", "REFUSED", "reasonCode", f.reasonCode(), "reasonMessage", f.reasonMessage()));
            };
        });
    }

    public static ServiceAdapter capture(PaymentSteps steps) {
        return new Remote("ledger.capture", call -> {
            Map<String, Object> in = call.inputs();
            String holdId = text(in, "holdId");
            return AdapterResult.completed(Map.of("journalId",
                    steps.capture(tenantId(call), stepKey(call, "capture", holdId), holdId, text(in, "creditorAccountId"))));
        });
    }

    public static ServiceAdapter completeOrder(PaymentSteps steps) {
        return new Remote("payments.completeOrder", call -> {
            Map<String, Object> in = call.inputs();
            Order o = steps.completeOrder(tenantId(call), stepKey(call, "complete", text(in, "paymentId")), text(in, "paymentId"),
                    text(in, "holdId"), text(in, "journalId"));
            return AdapterResult.completed(Map.of("status", o.status()));
        });
    }

    public static ServiceAdapter rejectOrder(PaymentSteps steps) {
        return new Remote("payments.rejectOrder", call -> {
            Map<String, Object> in = call.inputs();
            String code = text(in, "reasonCode");
            String message = text(in, "reasonMessage");
            Order o = steps.rejectOrder(tenantId(call), stepKey(call, "reject", text(in, "paymentId")), text(in, "paymentId"), code, message);
            return AdapterResult.completed(Map.of("status", o.status(), "reasonCode", code, "reasonMessage", message));
        });
    }

    private static String tenantId(AdapterCall call) {
        String explicit = text(call.inputs(), "tenantId");
        return explicit != null ? explicit : call.tenantId();
    }

    public static ServiceTaskHandler recordLimit(PaymentSteps steps) {
        return new Local("case.recordLimit", call -> {
            steps.recordLimit(serviceTenantId(call), text(call.inputs(), "paymentId"), text(call.inputs(), "decisionId"),
                    text(call.inputs(), "outcome"), money(call.inputs(), "dailyLimit"), money(call.inputs(), "projectedDailyTotal"));
            return HandlerResult.completed(Map.of());
        });
    }

    public static ServiceTaskHandler finish(PaymentSteps steps) {
        return new Local("case.finish", call -> {
            Map<String, Object> in = call.inputs();
            steps.finish(serviceTenantId(call), text(in, "paymentId"), text(in, "status"), text(in, "reasonCode"), text(in, "reasonMessage"),
                    text(in, "holdId"), text(in, "journalId"));
            return HandlerResult.completed(Map.of());
        });
    }

    private static String serviceTenantId(ServiceCall call) {
        String explicit = text(call.inputs(), "tenantId");
        return explicit != null ? explicit : call.tenantId();
    }

    public static ServiceTaskHandler buildReservations() {
        return new Local("case.buildReservations", call -> {
            Map<String, Object> ids = new LinkedHashMap<>();
            collectReservationIds(call.inputs().get("reservations"), ids);
            for (String stage : new String[] { "limit", "reserve", "screen" }) {
                Object stageResult = call.inputs().get(stage);
                if (stageResult instanceof Map<?, ?> m && m.get("facts") instanceof Map<?, ?> facts) {
                    collectReservationIds(facts, ids);
                }
            }
            for (String key : new String[] { "limitReservationId", "reservationId", "holdId", "freezeHoldId" }) {
                String value = text(call.inputs(), key);
                if (value != null) {
                    ids.put(key, value);
                }
            }
            return HandlerResult.completed(ids);
        });
    }

    /** Resolves an optional masked payee name from {@code validation.facts}, falling back cleanly when validation was skipped. */
    public static ServiceTaskHandler resolvePayeeName() {
        return new Local("case.resolvePayeeName", call -> {
            String masked = null;
            Object validation = call.inputs().get("validation");
            if (validation instanceof Map<?, ?> m && m.get("facts") instanceof Map<?, ?> facts) {
                Object raw = facts.get("payeeNameMasked");
                if (raw != null && !raw.toString().isEmpty()) {
                    masked = raw.toString();
                }
            }
            if (masked == null) {
                masked = text(call.inputs(), "fallback");
            }
            return HandlerResult.completed(Map.of("payeeNameMasked", masked == null ? "" : masked));
        });
    }

    private static void collectReservationIds(Object rawMap, Map<String, Object> target) {
        if (rawMap instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                String key = String.valueOf(k);
                if (key.endsWith("Id") && v != null && !v.toString().isBlank()) {
                    target.put(key, v);
                }
            });
        }
    }

    private static String stepKey(AdapterCall call, String defaultStep, String fallbackId) {
        String id = fallbackId != null ? fallbackId : call.idempotencyKey();
        return StepKey.fromInputs(call.inputs(), id, "payment-order", defaultStep).value();
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        // An optional value reaches the process as an empty string, because the engine treats a null variable as missing.
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }

    /** An optional money value: the engine's money, or its JSON form after the process state was stored; null when absent. */
    private static Money money(Map<String, Object> in, String name) {
        Object v = in.get(name);
        if (v instanceof io.github.dhluong90.bpm.expr.api.Money m) {
            return Money.ofMinor(m.currency(), m.minorUnits());
        }
        if (v instanceof Map<?, ?> m && m.get("currency") != null && m.get("minorUnits") instanceof Number n) {
            return Money.ofMinor(m.get("currency").toString(), n.longValue());
        }
        return null;
    }

    private static long number(Map<String, Object> in, String name) {
        Object v = in.get(name);
        if (v instanceof Number n) {
            return n instanceof BigDecimal b ? b.longValueExact() : n.longValue();
        }
        throw new IllegalArgumentException(name + " is not a number");
    }
}
