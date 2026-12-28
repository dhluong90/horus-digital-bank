package com.horus.bap.paymentprocess.adapter.out.process;

import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Starts the {@code payment-order} process in the embedded Process Engine, in the caller's transaction. What differs between
 * payment types (the creditor validation method) comes from the {@link PaymentTypeCatalog}, never from a branch on the type.
 */
public class EngineProcessLauncher implements ProcessLauncher {

    private static final Logger LOG = LoggerFactory.getLogger(EngineProcessLauncher.class);

    public static final String DEFINITION_KEY = "payment-order";

    /** The validation method of a type the catalogue does not list: a payment to an account at this bank. */
    static final String DEFAULT_METHOD_KIND = "ON_US_ACCOUNT";

    /** Holds processes:start only (application.yml). */
    private static final String PLAN_START_ROLE = "ROLE_PAYMENT_PLAN_START";

    private final ProcessEngine engine;
    private final StageToggleProperties stages;
    private final PaymentTypeCatalog types;
    private final PayeeNewness payees;
    private final OverseasLimitProperties overseasLimits;

    public EngineProcessLauncher(ProcessEngine engine) {
        this(engine, StageToggleProperties.defaults());
    }

    public EngineProcessLauncher(ProcessEngine engine, StageToggleProperties stages) {
        this(engine, stages, new PaymentTypeCatalog(Map.of()));
    }

    public EngineProcessLauncher(ProcessEngine engine, StageToggleProperties stages, PaymentTypeCatalog types) {
        this(engine, stages, types, c -> false);
    }

    /** Whether the payee a payment names is new: not the one it pays, or not yet paid with a confirmation. */
    @FunctionalInterface
    public interface PayeeNewness {
        boolean isNew(PaymentCase payment);
    }

    public EngineProcessLauncher(ProcessEngine engine, StageToggleProperties stages, PaymentTypeCatalog types, PayeeNewness payees) {
        this(engine, stages, types, payees, OverseasLimitProperties.defaults());
    }

    public EngineProcessLauncher(ProcessEngine engine, StageToggleProperties stages, PaymentTypeCatalog types, PayeeNewness payees,
                                 OverseasLimitProperties overseasLimits) {
        this.overseasLimits = overseasLimits == null ? OverseasLimitProperties.defaults() : overseasLimits;
        this.payees = payees;
        this.engine = engine;
        this.stages = stages == null ? StageToggleProperties.defaults() : stages;
        this.types = types;
    }

    /**
     * Reads newness from the customer record. The payee id is only a claim: the payee must be the paying customer's own and its saved
     * destination the one this payment goes to, as payments checks it at :authorise. Fails strict: a payee customer does not know, or a
     * destination that cannot be read, counts as new.
     */
    public static PayeeNewness payeeNewness(CustomerGateway customers, PaymentsGateway payments) {
        return c -> {
            try {
                return customers.payeeFacts(c.tenantId(), c.customerId(), c.payeeId())
                        .filter(f -> c.customerId().equals(f.partyId()) && !f.newPayee() && pays(c, f, payments)).isEmpty();
            } catch (RuntimeException e) {
                LOG.warn("payee lookup failed, counting payee {} as new: {}", c.payeeId(), e.getClass().getSimpleName());
                return true;
            }
        };
    }

    /** The payment goes to the saved destination: the same account at the same bank, or the PayNow value its name check was made for. */
    private static boolean pays(PaymentCase c, CustomerGateway.PayeeFacts saved, PaymentsGateway payments) {
        if (c.qrRef() != null) {
            return false; // a QR code is new each time, whoever it names
        }
        if (c.proxyLookupId() != null) {
            return !blank(saved.proxyValue()) && payments.proxyPayee(c.tenantId(), c.proxyLookupId())
                    .filter(p -> c.tenantId().equals(p.tenantId()) && c.customerId().equals(p.partyId()))
                    .filter(p -> saved.proxyValue().equals(p.value())).isPresent();
        }
        return blank(saved.proxyValue()) && !blank(saved.accountId()) && saved.accountId().equals(c.creditorAccountId())
                && bank(saved.bankCode()).equals(bank(c.creditorBankCode()));
    }

    private static String bank(String code) {
        return blank(code) ? "" : code.toUpperCase(Locale.ROOT);
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /**
     * A payee is known when the customer has saved it and already confirmed a payment to it; every other payee is new (D-165). Own accounts
     * (their owner was read when the case was opened) and billers from the bank's list are not new payees; a later payment of a plan uses
     * the approval given when the plan was made.
     */
    @Override
    public boolean payeeNew(PaymentCase c) {
        if (c.payeeId() != null && !c.payeeId().isBlank()) {
            return payees.isNew(c);
        }
        if (laterPaymentOfAPlan(c)) {
            return false;
        }
        return types.find(c.paymentType()).map(PaymentTypeCatalog.Settings::creditor)
                .map(k -> k != CreditorKind.OWN_ACCOUNT && k != CreditorKind.BILLER).orElse(true);
    }

    @Override
    public String start(PaymentCase c, String limitChannel, boolean payeeNew) {
        StartRequest request = StartRequest.of(DEFINITION_KEY).withBusinessKey(c.paymentId())
                .withVariables(variables(c, limitChannel, payeeNew))
                .withIdempotencyKey("pay:" + c.paymentId());
        SecurityContext previous = SecurityContextHolder.getContext();
        if (previous.getAuthentication() != null || !laterPaymentOfAPlan(c)) {
            return engine.start(request).id();
        }
        // A later payment of a plan starts on its day with nobody signed in (#732). For this one call the engine sees the tenant and the
        // customer of the stored case, with the right to start a process and no other.
        try {
            SecurityContext scoped = SecurityContextHolder.createEmptyContext();
            Jwt jwt = Jwt.withTokenValue("internal-plan-start").header("alg", "none").claim("tenant_id", c.tenantId())
                    .claim("customer_id", c.customerId()).claim("sub", "payment-process-plan-start").build();
            scoped.setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(PLAN_START_ROLE))));
            SecurityContextHolder.setContext(scoped);
            return engine.start(request).id();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private static boolean laterPaymentOfAPlan(PaymentCase c) {
        var schedule = c.schedule();
        return schedule.standingInstructionId() != null && schedule.occurrence() != null;
    }

    /**
     * The process variables of a new payment. {@code channel} is the customer-facing channel the rules read (today PWA);
     * {@code limitChannel} is the channel of the bank's caps (MOBILE or WEB, empty when the sender named none).
     */
    Map<String, Object> variables(PaymentCase c, String limitChannel, boolean payeeNew) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("tenantId", c.tenantId());
        vars.put("paymentId", c.paymentId());
        vars.put("paymentType", c.paymentType());
        vars.put("customerId", c.customerId());
        vars.put("debtorAccountId", c.debtorAccountId());
        vars.put("creditorAccountId", c.creditorAccountId() == null ? "" : c.creditorAccountId());
        vars.put("bankCode", c.creditorBankCode() == null ? "" : c.creditorBankCode());
        vars.put("creditorName", c.creditorName() == null ? "" : c.creditorName());
        // An overseas payment (M6): the kind, the hub route of its type, and what screening reads about the beneficiary. The account and the
        // rest of the beneficiary stay sealed in the case and are read where they are sent.
        vars.put("creditorKind", types.find(c.paymentType()).map(t -> t.creditor().name()).orElse(""));
        vars.put("creditorRoute", types.find(c.paymentType()).map(t -> t.route() == null ? "" : t.route()).orElse(""));
        vars.put("creditorCountry", c.overseasCountry() == null ? "" : c.overseasCountry());
        vars.put("creditorBank", c.overseasBank() == null ? "" : c.overseasBank());
        vars.put("creditorBankIds", c.overseasBankIds());
        vars.put("payeeId", c.payeeId() == null ? "" : c.payeeId());
        vars.put("lookupId", c.proxyLookupId() == null ? "" : c.proxyLookupId());
        vars.put("proxyLookupId", c.proxyLookupId() == null ? "" : c.proxyLookupId());
        vars.put("qrRef", c.qrRef() == null ? "" : c.qrRef());
        vars.put("billerCode", c.billerCode() == null ? "" : c.billerCode());
        var schedule = c.schedule().toAttrs();
        for (String key : new String[] {com.horus.bap.paymentprocess.domain.model.ScheduleSpec.EXECUTION_DATE,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.FREQUENCY, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.INTERVAL,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.COUNT, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.END_DATE,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.RULE, com.horus.bap.paymentprocess.domain.model.ScheduleSpec.INSTRUCTION_ID,
                com.horus.bap.paymentprocess.domain.model.ScheduleSpec.OCCURRENCE}) {
            vars.put(key, schedule.getOrDefault(key, "")); // every variable the create step reads exists, empty when not scheduled
        }
        vars.put("billRef", ""); // always empty: the reference stays in the case and is read where it is sent, never held in a variable
        vars.put("currency", c.amount().currency().getCurrencyCode());
        vars.put("amountMinor", c.amount().minorUnits());
        vars.put("remittance", c.remittanceInformation() == null ? "" : c.remittanceInformation());
        vars.put("endToEndId", c.endToEndId() == null ? "" : c.endToEndId());
        vars.put("uetr", c.uetr());
        vars.put("channel", "PWA");
        vars.put("limitChannel", limitChannel == null ? "" : limitChannel);
        vars.put("tenantProfileVersion", c.profileVersion());
        vars.put("occurrence", 1);
        vars.put("stageEnabled", true);
        vars.put("eligibilityEnabled", stages.eligibilityEnabled());
        vars.put("validationEnabled", stages.validationEnabled());
        vars.put("notifyEnabled", stages.notifyEnabled());
        vars.put("methodKind", types.find(c.paymentType()).map(PaymentTypeCatalog.Settings::methodKind).orElse(DEFAULT_METHOD_KIND));
        vars.put("nameConfirmed", true);
        vars.put("scope", "FULL");
        vars.put("postingScheme", postingScheme(c.paymentType()));
        vars.put("aboveThreshold", true);
        vars.put("payeeNameMasked", "");
        vars.put("stage", c.stage());
        vars.put("profileVersion", c.profileVersion());
        vars.put("attempts", c.attempts());
        vars.put("reservations", c.reservations());
        vars.put("eligibility", Map.of());
        vars.put("validation", Map.of());
        vars.put("limit", c.limit());
        vars.put("reserve", c.reserve());
        vars.put("screen", c.screen());
        vars.put("rail", Map.of());
        vars.put("posting", Map.of());
        vars.put("notify", Map.of());
        // pay-step-up inputs (#409). Payee newness comes from the customer record (#453), so a payment to a saved payee that was never paid
        // with step-up is asked for step-up here, as payments (:authorise) will require. The scam hint comes from the scam stage (#304):
        // scamDecision.scamHint, NONE until pay-scam-outcome has run.
        vars.put("amount", io.github.dhluong90.bpm.expr.api.Money.ofMinor(c.amount().currency().getCurrencyCode(), c.amount().minorUnits()));
        // The daily totals of the two overseas types are the bank's (or the tenant's) configuration, read by the pay-limits rule set.
        OverseasLimitProperties.Totals overseas = overseasLimits.forTenant(c.tenantId());
        vars.put("xbPaynowDailyLimit", io.github.dhluong90.bpm.expr.api.Money.ofMinor(overseas.paynowCrossBorder().currency().getCurrencyCode(),
                overseas.paynowCrossBorder().minorUnits()));
        vars.put("swiftOutDailyLimit", io.github.dhluong90.bpm.expr.api.Money.ofMinor(overseas.swiftOut().currency().getCurrencyCode(),
                overseas.swiftOut().minorUnits()));
        vars.put("payeeNew", payeeNew); // read before the transaction (payeeNew above)
        // A later payment of a plan runs under the approval stored with the plan (D-122): payments refuses its order when there is none. The
        // case's own occurrence says so; no request of a customer can name one.
        vars.put("ahead", Map.of("outcome", laterPaymentOfAPlan(c) ? "APPROVED" : "", "reasonCode", ""));
        vars.put("payeeAgeHours", 100000);
        vars.put("scamHint", "NONE");
        vars.put("scamFacts", Map.of());
        vars.put("scamSignals", Map.of());
        vars.put("scamDecision", Map.of("scamHint", "NONE"));
        vars.put("holdState", Map.of("status", "", "ended", false));
        // The device the customer pays from (the verified token named it) and the cooling-off result (#302).
        vars.put("deviceId", c.deviceId() == null ? "" : c.deviceId());
        vars.put("coolingFacts", Map.of());
        vars.put("coolingOff", Map.of());
        vars.put("screening", Map.of());
        vars.put("screeningRule", Map.of());
        vars.put("review", Map.of("action", "", "released", false, "occurrence", 1, "scope", "FULL"));
        vars.put("stops", Map.of("stopped", false, "reasonCode", ""));
        vars.put("auth", Map.of());
        vars.put("stepExpire", Map.of("notConfirmed", false));
        vars.put("stepSign", Map.of());
        vars.put("signRefusal", Map.of("count", 0, "exhausted", false));
        return vars;
    }

    private static String postingScheme(String paymentType) {
        if ("SG_BILL".equals(paymentType) || "BILL_PAYMENT".equals(paymentType)) {
            return "ONUS_BILL";
        }
        return "ONUS_TRANSFER";
    }
}
