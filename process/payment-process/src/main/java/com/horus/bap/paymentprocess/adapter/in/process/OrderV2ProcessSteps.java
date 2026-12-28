package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.in.StepUpSteps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.application.port.out.QrPayloadVault;
import com.horus.bap.paymentprocess.application.service.ConfirmMessages;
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

    record Remote(String name, Function<AdapterCall, AdapterResult> body) implements ServiceAdapter {
        @Override
        public AdapterResult execute(AdapterCall call) {
            try {
                TenantGuard.of(call); // checked before any step work; the value is read again by the step itself
                return body.apply(call);
            } catch (TenantGuard.TenantMismatchException e) {
                // Fail closed. The log names the step only: no tenant value, no payment data.
                LOG.warn("Step " + name + " refused: " + e.getMessage());
                return new AdapterResult.Failed(TenantGuard.ERROR_CODE, "the tenant of the step cannot be trusted", false);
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

    record Local(String name, Function<ServiceCall, HandlerResult> body) implements ServiceTaskHandler {
        @Override
        public HandlerResult handle(ServiceCall call) {
            return body.apply(call);
        }
    }

    /** The step for orders that carry no scanned QR (it refuses a case whose reference it cannot resolve). */
    private static String billReference(com.horus.bap.paymentprocess.application.port.out.BillReferences references, String tenant,
                                        String paymentId, String billerCode) {
        return billerCode == null || billerCode.isBlank() ? null : references.find(tenant, paymentId).orElse(null);
    }

    public static ServiceAdapter create(OrderV2Steps steps) {
        return create(steps, new QrPayloadVault() {
            @Override
            public String put(String tenantId, String paymentId, String payload, Instant expiresAt) {
                throw new UnsupportedOperationException("no QR vault");
            }

            @Override
            public java.util.Optional<String> find(String tenantId, String qrRef) {
                return java.util.Optional.empty();
            }

            @Override
            public void discard(String tenantId, String qrRef) {
                // nothing is held
            }
        }, (tenantId, paymentId) -> java.util.Optional.empty());
    }

    public static ServiceAdapter create(OrderV2Steps steps, QrPayloadVault qrVault,
                                        com.horus.bap.paymentprocess.application.port.out.BillReferences references) {
        return create(steps, qrVault, references, com.horus.bap.paymentprocess.application.port.out.OverseasCreditors.none());
    }

    public static ServiceAdapter create(OrderV2Steps steps, QrPayloadVault qrVault,
                                        com.horus.bap.paymentprocess.application.port.out.BillReferences references,
                                        com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseas) {
        return new Remote("payments.createOrderV2", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            String tenant = tenantId(call);
            // A QR payment holds only a reference; the payload is read here, sent once, and deleted whatever payments answered. Only a
            // retryable outage keeps it (the engine repeats this step) until its expiry removes it.
            String qrRef = text(in, "qrRef");
            String qrPayload = null;
            if (qrRef != null && !qrRef.isBlank()) {
                qrPayload = qrVault.find(tenant, qrRef).orElse(null);
                if (qrPayload == null) {
                    return new AdapterResult.Failed("QR_PAYLOAD_EXPIRED", "the scanned QR is no longer held; scan it again", false);
                }
            }
            // An overseas beneficiary is read from the sealed case here, sent once, and never held in a process variable. A case of an
            // overseas payment type whose beneficiary cannot be read is not sent: it fails and the engine does not retry it.
            com.horus.bap.paymentprocess.domain.model.OverseasCreditor beneficiary = null;
            if ("OVERSEAS".equals(text(in, "creditorKind"))) {
                beneficiary = overseas.find(tenant, paymentId).orElse(null);
                if (beneficiary == null) {
                    return new AdapterResult.Failed("OVERSEAS_CREDITOR_MISSING", "the overseas beneficiary of the case cannot be read", false);
                }
            }
            Order o;
            try {
                o = steps.create(tenant, key(call, "create", paymentId), new NewOrder(paymentId, text(in, "paymentType"),
                        text(in, "customerId"), text(in, "debtorAccountId"), null, text(in, "creditorAccountId"),
                        text(in, "creditorBankCode"), text(in, "creditorName"), Money.ofMinor(text(in, "currency"), number(in, "amountMinor")), text(in, "remittance"), text(in, "endToEndId"),
                        text(in, "uetr"), text(in, "payeeId"), text(in, "proxyLookupId"), qrPayload,
                        text(in, "billerCode"), billReference(references, tenant, paymentId, text(in, "billerCode")), scheduleOf(in),
                        text(in, "creditorRoute"), beneficiary));
            } catch (DownstreamUnavailableException e) {
                throw e;
            } catch (RuntimeException e) {
                discard(qrVault, tenant, qrRef);
                throw e;
            }
            discard(qrVault, tenant, qrRef);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("paymentId", o.paymentId());
            out.put("status", o.status());
            putAmount(out, Money.ofMinor(text(in, "currency"), number(in, "amountMinor")));
            if (o.projectedDailyTotal() == null) {
                // payments refused the order (a QR or name check refusal): nothing exists there, the process ends the case rejected.
                out.put("reasonCode", o.reasonCode());
                out.put("reasonMessage", o.reasonMessage());
                return AdapterResult.completed(out);
            }
            // The rule set reads money as the engine's own money value, in minor units.
            out.put("projectedDailyTotal", io.github.dhluong90.bpm.expr.api.Money.ofMinor(
                    o.projectedDailyTotal().currency().getCurrencyCode(), o.projectedDailyTotal().minorUnits()));
            return AdapterResult.completed(out);
        });
    }

    /** What the order pays: the later steps take it from here, because the customer may change it while the order waits (#740). */
    private static void putAmount(Map<String, Object> out, Money amount) {
        out.put("amount", io.github.dhluong90.bpm.expr.api.Money.ofMinor(amount.currency().getCurrencyCode(), amount.minorUnits()));
        out.put("amountMinor", amount.minorUnits());
    }

    /** What the case carried about the date and the repeat (empty text when the payment is for today). */
    private static com.horus.bap.paymentprocess.domain.model.ScheduleSpec scheduleOf(Map<String, Object> in) {
        Map<String, String> attrs = new LinkedHashMap<>();
        for (String key : new String[] {com.horus.bap.paymentprocess.domain.model.ScheduleSpec.EXECUTION_DATE,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.FREQUENCY, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.INTERVAL,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.COUNT, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.END_DATE,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.RULE, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.INSTRUCTION_ID,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.OCCURRENCE}) {
            String v = text(in, key);
            if (v != null && !v.isBlank()) {
                attrs.put(key, v);
            }
        }
        var spec = com.horus.bap.paymentprocess.domain.model.ScheduleSpec.fromAttrs(attrs);
        return spec.isEmpty() && spec.occurrence() == null ? null : spec;
    }

    private static void discard(QrPayloadVault vault, String tenant, String qrRef) {
        if (qrRef != null && !qrRef.isBlank()) {
            vault.discard(tenant, qrRef);
        }
    }

    /**
     * Reads the order again after a scheduled payment came due (#311): the daily total it counted on the day it was made is stale,
     * and every check that follows (limits, screening, the rest) must run on today's figures.
     */
    public static ServiceAdapter readOrder(OrderV2Steps steps) {
        return new Remote("payments.readOrder", call -> {
            Order o = steps.readAgain(tenantId(call), text(call.inputs(), "paymentId"));
            Map<String, Object> out = new LinkedHashMap<>();
            putAmount(out, o.amount());
            out.put("paymentId", o.paymentId());
            out.put("status", o.status());
            if (o.projectedDailyTotal() != null) {
                out.put("projectedDailyTotal", io.github.dhluong90.bpm.expr.api.Money.ofMinor(
                        o.projectedDailyTotal().currency().getCurrencyCode(), o.projectedDailyTotal().minorUnits()));
            }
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
            if (Boolean.parseBoolean(text(in, "mayHaveEnded"))) {
                boolean rejected = steps.rejectUnlessEnded(tenantId(call), key(call, "reject", paymentId), paymentId, code, message);
                return AdapterResult.completed(Map.of("alreadyEnded", !rejected, "reasonCode", code, "reasonMessage", message));
            }
            Order o = steps.reject(tenantId(call), key(call, "reject", paymentId), paymentId, code, message);
            return AdapterResult.completed(Map.of("status", o.status(), "reasonCode", code, "reasonMessage", message));
        });
    }

    /**
     * Payments holds the order for a check (#305). Instances of an older definition run this handler too and do not wait: only the input
     * {@code waitsForDecision} of the definition says that the instance does (#676).
     */
    public static ServiceAdapter holdForReview(OrderV2Steps steps) {
        return new Remote("payments.holdOrderForReview", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            Order o = steps.holdForReview(tenantId(call), key(call, "hold-review", paymentId), paymentId, text(call.inputs(), "reviewCaseId"),
                    "true".equals(text(call.inputs(), "waitsForDecision")));
            return AdapterResult.completed(Map.of("status", o.status()));
        });
    }

    /** The screening answered a true hit: payments blocks the order. The case is told generically, as the customer is. */
    public static ServiceAdapter block(OrderV2Steps steps) {
        return new Remote("payments.blockOrderV2", call -> {
            Map<String, Object> in = call.inputs();
            String paymentId = text(in, "paymentId");
            Order o = steps.block(tenantId(call), key(call, "block", paymentId), paymentId, text(in, "reasonCode"), text(in, "reviewCaseId"));
            return AdapterResult.completed(Map.of("status", o.status(), "reasonCode", "PAYMENT_BLOCKED",
                    "reasonMessage", "This payment cannot be made right now. Nothing was sent."));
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
            Money perPayment = money(in, "perTxnLimit");
            if (in.get("perTxnLimit") != null && perPayment == null) {
                // Fail closed: a cap that is there but cannot be read must not become "no cap".
                throw new IllegalArgumentException("perTxnLimit cannot be read as money");
            }
            return AdapterResult.completed(steps.reserveLimit(tenantId(call), key(call, "reserve-limit", paymentId), text(in, "customerId"),
                    limitType, paymentId, Money.ofMinor(text(in, "currency"), number(in, "amountMinor")), limit, perPayment,
                    text(in, "limitChannel")));
        });
    }

    /** Reads the limits behind a refusal (#628). With {@code known} false the refusal goes on without figures. */
    public static ServiceAdapter limitPosition(OrderV2Steps steps) {
        return new Remote("payments.limitPosition", call -> {
            Map<String, Object> in = call.inputs();
            String limitType = text(in, "limitType") == null ? text(in, "paymentType") : text(in, "limitType");
            return AdapterResult.completed(steps.limitPosition(tenantId(call), text(in, "customerId"), limitType, text(in, "currency"),
                    text(in, "limitChannel")).map(p -> {
                        Map<String, Object> out = new java.util.LinkedHashMap<>();
                        out.put("known", true);
                        out.put("reserved", variable(p.reserved()));
                        out.put("bankDaily", variable(p.bankDaily()));
                        out.put("bankPerPayment", variable(p.bankPerPayment()));
                        out.put("customerDaily", variable(p.customerDaily()));
                        return out;
                    }).orElse(Map.of("known", false, "reserved", "", "bankDaily", "", "bankPerPayment", "", "customerDaily", "")));
        });
    }

    /** An absent amount reaches the process as an empty string (the engine treats null as missing). */
    private static Object variable(Money m) {
        return m == null ? "" : io.github.dhluong90.bpm.expr.api.Money.ofMinor(m.currency().getCurrencyCode(), m.minorUnits());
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

    /** Local step: the rule asked nothing of a payment for a later date (D-122). */
    public static ServiceTaskHandler notNeededAhead(StepUpSteps steps) {
        return new Local("case.stepUpNotNeededAhead", call -> {
            steps.notNeededAhead(TenantGuard.of(call), text(call.inputs(), "paymentId"));
            return HandlerResult.completed(Map.of());
        });
    }

    /** VALIDATED to PENDING_AUTH; the result carries when the wait for the customer began. */
    public static ServiceAdapter requestAuthorisation(StepUpSteps steps) {
        return new Remote("payments.requestAuthorisation", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            return AdapterResult.completed(steps.requestAuthorisation(tenantId(call), key(call, "request-auth", paymentId), paymentId,
                    new StepUpSteps.Ask(text(call.inputs(), "authKind"), text(call.inputs(), "reasonCode"),
                            text(call.inputs(), "limitReservationId"), text(call.inputs(), "proxyLookupId"), released(call.inputs()))));
        });
    }

    /** Whether the bank let the payment go after it was held, so the customer has to come back to it. */
    private static boolean released(Map<String, Object> in) {
        return "RELEASED".equals(text(in, "holdStatus")) || Boolean.parseBoolean(text(in, "reviewReleased"));
    }

    /** Tells the customer once that a payment waits for them, or that it was not confirmed in time (#716). It never stops the payment. */
    public static ServiceAdapter tellCustomer(ConfirmMessages messages) {
        return new Remote("customer.tellConfirmation", call -> {
            Map<String, Object> in = call.inputs();
            if (Boolean.parseBoolean(text(in, "enabled"))) {
                messages.tell(tenantId(call), text(in, "customerId"), text(in, "paymentId"), ConfirmMessages.Kind.valueOf(text(in, "message")));
            }
            return AdapterResult.completed(Map.of());
        });
    }

    /** Hands the customer's one-time token to payments, which spends it at iam. The token is never logged. */
    public static ServiceAdapter signOrder(StepUpSteps steps) {
        return new Remote("payments.signOrder", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            String token = text(call.inputs(), "stepUpTokenRef");
            if (token == null) {
                return new AdapterResult.Failed("STEP_ERROR", "no step-up token", false);
            }
            // One key per token, so a retry of this step repeats the request and a second token is a second request.
            String key = StepKey.fromInputs(call.inputs(), paymentId, PROCESS, "sign").value() + ":" + sha256(token);
            return AdapterResult.completed(steps.sign(tenantId(call), key, paymentId, token));
        });
    }

    /** The step-up window passed: PENDING_AUTH to EXPIRED. */
    public static ServiceAdapter expireOrder(StepUpSteps steps) {
        return new Remote("payments.expireOrder", call -> {
            String paymentId = text(call.inputs(), "paymentId");
            boolean exhausted = Boolean.TRUE.equals(call.inputs().get("attemptsExhausted"));
            return AdapterResult.completed(steps.expire(tenantId(call), key(call, "expire", paymentId), paymentId, exhausted,
                    text(call.inputs(), "lapseCode")));
        });
    }

    /** Local step on each engine beat of the step-up wait: whether the tenant's window has passed. Calls nothing. */
    public static ServiceTaskHandler stepUpDue(StepUpSteps steps) {
        return new Local("case.stepUpDue", call -> {
            Map<String, Object> out = new LinkedHashMap<>();
            Instant confirmBy = instant(call.inputs(), "confirmBy"); // absent for a payment that began to wait on an earlier version
            out.put("due", confirmBy != null ? steps.passed(confirmBy) : steps.windowPassed(TenantGuard.of(call),
                    instant(call.inputs(), "waitingSince"), instant(call.inputs(), "validUntil")));
            return HandlerResult.completed(out);
        });
    }

    /** Local step after a refused sign: counts it against the per-order cap. */
    public static ServiceTaskHandler stepUpRefused(StepUpSteps steps) {
        return new Local("case.stepUpRefused", call -> {
            Object n = call.inputs().get("refused");
            return HandlerResult.completed(steps.countRefusal(n instanceof Number num ? num.intValue() : 0));
        });
    }

    /** Local step that removes the stored step-up token once payments has answered the sign; the instance only ever held its reference. */
    public static ServiceTaskHandler clearStepUpToken(StepUpSteps steps) {
        return new Local("case.clearStepUpToken", call -> {
            steps.discardToken(TenantGuard.of(call), text(call.inputs(), "stepUpTokenRef"));
            return HandlerResult.completed(Map.of());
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
            out.put("due", steps.hubTickDue(TenantGuard.of(call), instant(in, "readAt"), isPending));
            return HandlerResult.completed(out);
        });
    }

    /** Local step: its inputs become its result, to shape a variable from literals and paths. */
    public static ServiceTaskHandler echo() {
        return new Local("case.echo", call -> HandlerResult.completed(new LinkedHashMap<>(call.inputs())));
    }

    private static String tenantId(AdapterCall call) {
        return TenantGuard.of(call);
    }

    private static String key(AdapterCall call, String step, String paymentId) {
        return StepKey.fromInputs(call.inputs(), paymentId != null ? paymentId : call.idempotencyKey(), PROCESS, step).value();
    }

    /** First 16 hex characters of SHA-256: the token itself never appears in a key. */
    static String sha256(String value) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant instant(Map<String, Object> in, String name) {
        String v = text(in, name);
        return v == null ? null : Instant.parse(v);
    }

    private static String text(Map<String, Object> in, String name) {
        Object v = in.get(name);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }

    static Money money(Map<String, Object> in, String name) {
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
