package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.in.RuleDecisionSteps;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Connects the local case steps of the {@code payment-order} process to the application. The order steps are
 * {@link OrderV2ProcessSteps}.
 */
public final class PaymentProcessSteps {

    private PaymentProcessSteps() {
    }

    private record Local(String name, Function<ServiceCall, HandlerResult> body) implements ServiceTaskHandler {
        @Override
        public HandlerResult handle(ServiceCall call) {
            return body.apply(call);
        }
    }

    public static ServiceTaskHandler recordLimit(PaymentSteps steps) {
        return new Local("case.recordLimit", call -> {
            steps.recordLimit(serviceTenantId(call), text(call.inputs(), "paymentId"), text(call.inputs(), "decisionId"),
                    text(call.inputs(), "outcome"), money(call.inputs(), "dailyLimit"), money(call.inputs(), "projectedDailyTotal"));
            return HandlerResult.completed(Map.of());
        });
    }

    /** Names the limit that binds and keeps the figures the customer is shown (#628); the order is then refused with the reason given back. */
    public static ServiceTaskHandler recordLimitRefusal(PaymentSteps steps) {
        return new Local("case.recordLimitRefusal", call -> {
            Map<String, Object> in = call.inputs();
            LimitPosition position = Boolean.TRUE.equals(in.get("known"))
                    ? new LimitPosition(money(in, "reserved"), money(in, "bankDaily"), money(in, "bankPerPayment"), money(in, "customerDaily"))
                    : null;
            LimitRefusal r = steps.recordLimitRefusal(serviceTenantId(call), text(in, "paymentId"), text(in, "reasonCode"),
                    text(in, "reasonMessage"), money(in, "dailyLimit"), money(in, "perTxnLimit"), money(in, "projectedDailyTotal"), position);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reasonCode", r.reasonCode() == null ? "" : r.reasonCode());
            out.put("reasonMessage", r.reasonMessage() == null ? "" : r.reasonMessage());
            return HandlerResult.completed(out);
        });
    }

    /**
     * Queues one rule decision for the payments trace (#329). Runs in the engine's transaction beside the step that took the decision; the
     * post to payments is made later by the relay. The tenant is the token's, never a variable.
     */
    public static ServiceTaskHandler reportRuleDecision(RuleDecisionSteps steps) {
        return new Local("case.reportRuleDecision", call -> {
            steps.report(serviceTenantId(call), text(call.inputs(), "paymentId"), text(call.inputs(), "stage"), text(call.inputs(), "decisionId"));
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

    /** The reason payments refused the order, as the rejected case's reason (the order does not exist there, so nothing is rejected in payments). */
    public static ServiceTaskHandler refuseCreate() {
        return new Local("case.refuseCreate", call -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reasonCode", text(call.inputs(), "reasonCode"));
            out.put("reasonMessage", text(call.inputs(), "reasonMessage"));
            return HandlerResult.completed(out);
        });
    }

    /**
     * The facts the {@code pay-cooling-off} rule set reads (#302). A payment with no saved payee is to a new payee: nothing says the
     * customer has paid it before.
     */
    public static ServiceTaskHandler coolingOffFacts(CoolingOffSteps steps) {
        return new Local("case.coolingOffFacts", call -> {
            Map<String, Object> in = call.inputs();
            boolean newPayee = text(in, "payeeId") == null || Boolean.TRUE.equals(in.get("payeeNew"));
            CoolingOffSteps.Facts f = steps.facts(serviceTenantId(call), text(in, "paymentId"), text(in, "customerId"),
                    text(in, "deviceId"), text(in, "paymentType"), newPayee,
                    Money.ofMinor(text(in, "currency"), ((Number) in.get("amountMinor")).longValue()),
                    "APPROVED".equals(text(in, "ahead")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("enabled", f.enabled());
            out.put("deviceAgeHours", f.deviceAgeHours());
            out.put("coolingOffHours", f.coolingOffHours());
            out.put("ownAccount", f.ownAccount());
            out.put("newPayee", f.newPayee());
            out.put("totalDuring", io.github.dhluong90.bpm.expr.api.Money.ofMinor(f.totalDuring().currency().getCurrencyCode(),
                    f.totalDuring().minorUnits()));
            out.put("maxTotal", io.github.dhluong90.bpm.expr.api.Money.ofMinor(f.maxTotal().currency().getCurrencyCode(),
                    f.maxTotal().minorUnits()));
            // An absent value reaches the process as an empty string (the engine treats null as missing).
            out.put("opensAt", f.opensAt() == null ? "" : f.opensAt().toString());
            return HandlerResult.completed(out);
        });
    }

    /** Screens the creditor of the order (#305). The answer is data for the {@code pay-screening} rule set; an outage is an {@code ERROR} answer. */
    public static ServiceTaskHandler screen(com.horus.bap.paymentprocess.application.port.in.ScreeningSteps steps) {
        return new Local("case.screen", call -> {
            Map<String, Object> in = call.inputs();
            Money amount = Money.ofMinor(text(in, "currency"), ((Number) in.get("amountMinor")).longValue());
            // An overseas payment is screened by name, bank and country whatever creditorAccountId holds; a payment of an overseas type with no
            // country (or no name) is not skipped but answered ERROR, which the rule set rejects (M6, #334).
            boolean overseas = text(in, "creditorCountry") != null || "OVERSEAS".equals(text(in, "creditorKind"));
            // An order that is overseas and proxy at once has two creditors and no way to know which one the client meant. Neither the client's
            // creditorName nor the lookup's name may stand for the other, so nothing is screened and the answer is ERROR, which rejects (fail closed).
            var a = overseas && text(in, "proxyLookupId") != null
                    ? new com.horus.bap.paymentprocess.application.port.in.ScreeningSteps.Answer("ERROR", "")
                    : overseas
                    ? steps.screenOverseas(serviceTenantId(call), text(in, "paymentId"), text(in, "customerId"), text(in, "creditorName"),
                            bankIds(in.get("creditorBankIds"), text(in, "creditorBank")), text(in, "creditorCountry"), amount)
                    : text(in, "proxyLookupId") != null
                    ? steps.screenProxy(serviceTenantId(call), text(in, "paymentId"), text(in, "customerId"), text(in, "proxyLookupId"), amount)
                    : "BILLER".equals(text(in, "creditorKind"))
                    ? steps.screenBiller(serviceTenantId(call), text(in, "paymentId"), text(in, "customerId"), text(in, "billerCode"), amount)
                    : steps.screen(serviceTenantId(call), text(in, "paymentId"), text(in, "paymentType"), text(in, "debtorAccountId"), text(in, "creditorAccountId"), text(in, "bankCode"), text(in, "customerId"),
                    text(in, "creditorName"), amount);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("screeningStatus", a.status());
            // The reference names the compliance review case; with none given, the payment id does.
            out.put("reviewCaseId", a.screeningRef().isEmpty() ? text(in, "paymentId") : a.screeningRef());
            // Every reference of every check, so the audit keeps the answer of the one that did not decide the outcome (M6).
            out.put("screeningRefs", String.join(",", a.allRefs()));
            if ("EXEMPT_OWN_ACCOUNT".equals(a.status())) {
                // Working copy only (D-110): the immutable audit record is the one payments wrote before this answer was given.
                out.put("exemptionReason", "EXEMPT_OWN_ACCOUNT");
                out.put("exemptDebtorAccountId", text(in, "debtorAccountId"));
                out.put("exemptCreditorAccountId", text(in, "creditorAccountId"));
                out.put("exemptCustomerId", text(in, "customerId"));
                org.slf4j.LoggerFactory.getLogger(PaymentProcessSteps.class).debug(
                        "screening exempt EXEMPT_OWN_ACCOUNT payment={} customer={} debtorAccount={} creditorAccount={}",
                        text(in, "paymentId"), text(in, "customerId"), text(in, "debtorAccountId"), text(in, "creditorAccountId"));
            }
            return HandlerResult.completed(out);
        });
    }

    /** The bank identifiers the case holds; a case started before they were kept has only the label. */
    private static Map<String, String> bankIds(Object ids, String label) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ids instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (v instanceof String t && !t.isBlank()) {
                    out.put(String.valueOf(k), t);
                }
            });
        }
        if (out.isEmpty() && label != null && !label.isBlank()) {
            out.put("name", label);
        }
        return out;
    }

    /** Keeps the end of the cooling-off on the case the rule set refused. */
    public static ServiceTaskHandler recordOpensAt(CoolingOffSteps steps) {
        return new Local("case.recordOpensAt", call -> {
            // The tenant is checked first, whatever the inputs hold.
            String tenant = serviceTenantId(call);
            String opensAt = text(call.inputs(), "opensAt");
            if (opensAt != null) {
                steps.recordOpensAt(tenant, text(call.inputs(), "paymentId"), java.time.Instant.parse(opensAt));
            }
            return HandlerResult.completed(Map.of());
        });
    }

    private static String serviceTenantId(ServiceCall call) {
        return TenantGuard.of(call);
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

}
