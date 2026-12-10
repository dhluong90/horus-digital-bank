package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.springframework.web.client.RestClientResponseException;

/**
 * The Payment Order v2 steps of {@code payment-order} and {@code pay-hub-submit-v1} (#274). Remote steps run outside any
 * database transaction with a key derived from the payment id, so an engine retry repeats the same request.
 */
public final class OrderV2ProcessSteps {

    private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog(OrderV2ProcessSteps.class);
    private static final String PROCESS = "payment-order";

    private OrderV2ProcessSteps() {
    }

    private record Remote(String name, Function<AdapterCall, AdapterResult> body) implements ServiceAdapter {
        @Override
        public AdapterResult execute(AdapterCall call) {
            try {
                tenantId(call);
                return body.apply(call);
            } catch (TenantMismatchException e) {
                // Fail closed. The log names the step only: no tenant value, no payment data.
                LOG.warn("Step " + name + " refused: a tenantId process variable disagrees with the token tenant");
                return new AdapterResult.Failed("TENANT_MISMATCH", "tenantId variable disagrees with the authenticated tenant", false);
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

    public static ServiceAdapter create(OrderV2Steps steps) {
        return new Remote("payments.createOrderV2", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            Order o = steps.create(tenantId(call), key(call, "create", paymentId), new NewOrder(paymentId, text(in, "paymentType"),
                    text(in, "customerId"), text(in, "debtorAccountId"), null, text(in, "creditorAccountId"),
                    Money.ofMinor(text(in, "currency"), number(in, "amountMinor")), text(in, "remittance"), text(in, "endToEndId"),
                    text(in, "uetr")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("paymentId", o.paymentId());
            out.put("status", o.status());
            // The rule set reads money as the engine's own money value, in minor units.
            out.put("projectedDailyTotal", io.github.dhluong90.bpm.expr.api.Money.ofMinor(
                    o.projectedDailyTotal().currency().getCurrencyCode(), o.projectedDailyTotal().minorUnits()));
            return AdapterResult.completed(out);
        });
    }

    public static ServiceAdapter validate(OrderV2Steps steps) {
        return new Remote("payments.validateOrder", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            return AdapterResult.completed(Map.of("status", steps.validate(tenantId(call), key(call, "validate", paymentId), paymentId)
                    .status()));
        });
    }

    public static ServiceAdapter reject(OrderV2Steps steps) {
        return new Remote("payments.rejectOrderV2", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            String code = text(in, "reasonCode");
            String message = text(in, "reasonMessage") == null ? code : text(in, "reasonMessage");
            Order o = steps.reject(tenantId(call), key(call, "reject", paymentId), paymentId, code, message);
            return AdapterResult.completed(Map.of("status", o.status(), "reasonCode", code, "reasonMessage", message));
        });
    }

    public static ServiceAdapter reserveLimit(OrderV2Steps steps) {
        return new Remote("payments.reserveLimit", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            Money limit = money(in, "dailyLimit");
            if (limit == null) {
                throw new IllegalArgumentException("dailyLimit is missing: the limit rule set gave no daily limit");
            }
            String limitType = text(in, "limitType") == null ? text(in, "paymentType") : text(in, "limitType");
            return AdapterResult.completed(steps.reserveLimit(tenantId(call), key(call, "reserve-limit", paymentId), text(in, "customerId"),
                    limitType, paymentId, Money.ofMinor(text(in, "currency"), number(in, "amountMinor")), limit));
        });
    }

    public static ServiceAdapter releaseLimit(OrderV2Steps steps) {
        return new Remote("payments.releaseLimit", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            steps.releaseLimit(tenantId(call), key(call, "release-limit", paymentId), paymentId);
            return AdapterResult.completed(Map.of("released", true));
        });
    }

    public static ServiceAdapter authorise(OrderV2Steps steps) {
        return new Remote("payments.authoriseOrder", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            return AdapterResult.completed(steps.authorise(tenantId(call), key(call, "authorise", paymentId), paymentId,
                    text(in, "limitReservationId")));
        });
    }

    /** The one call to the hub (D-082); the engine retries it with the same key only while payments says nothing was sent. */
    public static ServiceAdapter submitToHub(OrderV2Steps steps) {
        return new Remote("payments.submitToHub", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            Order o = steps.submitToHub(tenantId(call), StepKey.of(paymentId, "pay-hub-submit-v1", "submit", 1).value(), paymentId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", o.status());
            out.put("submissionState", o.submissionState() == null ? "" : o.submissionState());
            return AdapterResult.completed(out);
        });
    }

    /** Remote step: one read of the order (the tick), with a status query when one is due. */
    public static ServiceAdapter hubCheck(OrderV2Steps steps) {
        return new Remote("payments.hubCheck", call -> {
            Map<String, Object> in = call.inputs();
            Object q = in.get("queries");
            int queries = q instanceof Number n ? n.intValue() : q == null ? 0 : Integer.parseInt(q.toString());
            return AdapterResult.completed(steps.hubCheck(tenantId(call), text(in, "paymentId"), queries,
                    instant(in, "waitingSince")));
        });
    }

    /** Local step: the wait variable at the start of the hub wait. */
    public static ServiceTaskHandler hubWaitStart(OrderV2Steps steps) {
        return new Local("case.hubWaitStart", call -> HandlerResult.completed(steps.hubWaitStart()));
    }

    /** Local step on each engine beat: whether the tenant's tick has come, so the order is read. Calls nothing. */
    public static ServiceTaskHandler hubTickDue(OrderV2Steps steps) {
        return new Local("case.hubTickDue", call -> {
            Map<String, Object> in = call.inputs();
            Object pending = in.get("pending");
            boolean isPending = pending instanceof Boolean b ? b : pending != null && Boolean.parseBoolean(pending.toString());
            // The tenant is always the instance's, from the token that started it; no process variable can pick another
            // tenant's policy.
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("due", steps.hubTickDue(call.tenantId(), instant(in, "readAt"), isPending));
            return HandlerResult.completed(out);
        });
    }

    /** Local step: its inputs become its result, to shape a variable from literals and paths. */
    public static ServiceTaskHandler echo() {
        return new Local("case.echo", call -> HandlerResult.completed(new LinkedHashMap<>(call.inputs())));
    }

    /** The tenant is the token's. A {@code tenantId} variable never selects it; one that disagrees fails the step. */
    private static String tenantId(AdapterCall call) {
        String fromToken = call.tenantId();
        String variable = text(call.inputs(), "tenantId");
        if (variable != null && !variable.equals(fromToken)) {
            throw new TenantMismatchException();
        }
        return fromToken;
    }

    private static final class TenantMismatchException extends RuntimeException {
        TenantMismatchException() {
            super("tenantId variable disagrees with the token tenant", null, false, false);
        }
    }

    private static String key(AdapterCall call, String step, String paymentId) {
        return StepKey.fromInputs(call.inputs(), paymentId != null ? paymentId : call.idempotencyKey(), PROCESS, step).value();
    }

    private static Instant instant(Map<String, Object> in, String name) {
        String v = text(in, name);
        return v == null ? null : Instant.parse(v);
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }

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
