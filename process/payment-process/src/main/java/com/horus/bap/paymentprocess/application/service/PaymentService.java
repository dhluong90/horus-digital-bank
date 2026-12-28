package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory.OwnedAccount;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.util.UUID;
import java.util.function.Supplier;

public class PaymentService implements PaymentUseCase, PaymentSteps {

    /** The rule set that decides the daily limit; the case records which version of it decided. */
    public static final String LIMIT_RULE_SET = "pay-limits";

    private final CaseStore cases;
    private final ProcessLauncher launcher;
    private final AccountDirectory accounts;
    private final LimitDecisionLookup decisions;
    private final Supplier<String> paymentIds;
    private final Clock clock;
    private final ZoneId limitZone;
    private final PaymentTypeCatalog types;
    private final com.horus.bap.paymentprocess.application.port.out.QrPayloadVault qrVault;
    private final java.time.Duration qrPayloadTtl;
    private final com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseas;
    private final com.horus.bap.paymentprocess.application.port.out.CreditorBinder binder;
    private final PayeeNames names;

    public PaymentService(CaseStore cases, ProcessLauncher launcher, AccountDirectory accounts, LimitDecisionLookup decisions,
                          Supplier<String> paymentIds, Clock clock, ZoneId limitZone, PaymentTypeCatalog types,
                          com.horus.bap.paymentprocess.application.port.out.QrPayloadVault qrVault, java.time.Duration qrPayloadTtl,
                          com.horus.bap.paymentprocess.application.port.out.OverseasCreditors overseas,
                          com.horus.bap.paymentprocess.application.port.out.CreditorBinder binder, PayeeNames names) {
        this.names = names;
        this.binder = binder;
        this.overseas = overseas;
        this.qrVault = qrVault;
        this.qrPayloadTtl = qrPayloadTtl;
        this.cases = cases;
        this.launcher = launcher;
        this.accounts = accounts;
        this.decisions = decisions;
        this.paymentIds = paymentIds;
        this.clock = clock;
        this.limitZone = limitZone;
        this.types = types;
    }

    @Override
    public Prepared prepare(StartPayment c) {
        PaymentTypeCatalog.Settings type = typeOf(c);
        OwnedAccount debtor = accounts.ownedAccount(c.tenantId(), c.customerId(), c.debtorAccountId())
                .orElseThrow(() -> new PaymentFailure("ACCOUNT_NOT_OWNED", "The account to pay from is not one of your accounts."));
        ScheduleSpec plan = c.schedule();
        PaymentCase stored = !ofPlan(plan) ? null
                : cases.find(c.tenantId(), occurrenceId(c.tenantId(), plan.standingInstructionId(), plan.occurrence())).orElse(null);
        if (stored != null) { // it has its payee; no name is read a second time
            return new Prepared(stored, stored.instanceId() == null && launcher.payeeNew(stored), c.channel(), null);
        }
        PaymentCase payment = switch (type.creditor()) {
            case OWN_ACCOUNT -> toOwnAccount(c);
            case OTHER_BANK_ACCOUNT -> toOtherBank(c, otherBankPayee(c));
            case PROXY -> toProxy(c);
            case BILLER -> toBiller(c);
            case OVERSEAS -> toOverseas(c, type, overseasPayee(c));
        };
        if (!debtor.currency().equals(c.amount().currency().getCurrencyCode())) {
            throw new PaymentFailure("CURRENCY_MISMATCH", "The amount is not in the currency of the account to pay from.");
        }
        payment = payment.withDevice(c.deviceId());
        if (plan != null && !plan.isEmpty()) {
            payment = payment.withAttrs(plan.toAttrs());
        }
        return new Prepared(payment, launcher.payeeNew(payment), c.channel(), type.creditor() == CreditorKind.PROXY ? c.qrPayload() : null);
    }

    private PaymentTypeCatalog.Settings typeOf(StartPayment c) {
        return types.find(c.paymentType()).orElseThrow(
                () -> new PaymentFailure("PAYMENT_TYPE_INACTIVE", "This payment type is not active."));
    }

    @Override
    public PaymentCase start(Prepared p) {
        PaymentCase payment = p.payment();
        PaymentCase stored = ofPlan(payment.schedule()) ? cases.find(payment.tenantId(), payment.paymentId()).orElse(null) : null;
        if (stored != null) { // the same occurrence started again after a crash: one case, launched now if the crash came before that
            if (stored.instanceId() == null) {
                // Newness was read for the payee of p; it says nothing about another one.
                launch(stored, p.channel(), p.payeeNew() || !samePayee(stored, payment));
            }
            return stored;
        }
        if (!isBlank(p.qrPayload())) {
            // The payload waits in the vault under an opaque reference; the case and the process only hold the reference.
            payment = payment.withQrRef(qrVault.put(payment.tenantId(), payment.paymentId(), p.qrPayload(), clock.instant().plus(qrPayloadTtl)));
        }
        cases.insert(payment);
        launch(payment, p.channel(), p.payeeNew());
        return payment;
    }

    /** The same saved payee and the same destination: newness is read for both together (D-165). */
    private static boolean samePayee(PaymentCase a, PaymentCase b) {
        return Objects.equals(a.payeeId(), b.payeeId()) && Objects.equals(a.creditorAccountId(), b.creditorAccountId())
                && Objects.equals(a.creditorBankCode(), b.creditorBankCode()) && Objects.equals(a.proxyLookupId(), b.proxyLookupId());
    }

    private void launch(PaymentCase payment, String channel, boolean payeeNew) {
        cases.setInstanceId(payment.tenantId(), payment.paymentId(), launcher.start(payment, channel, payeeNew));
    }

    private static boolean ofPlan(ScheduleSpec s) {
        return s != null && s.standingInstructionId() != null && s.occurrence() != null;
    }

    /**
     * The payment id of an occurrence is fixed by its plan and number, so starting it twice (a crash, a redelivery, the sweep) cannot make two
     * cases: the second start finds the first. Any other payment takes the next id.
     */
    private String idFor(StartPayment c) {
        ScheduleSpec s = c.schedule();
        if (!ofPlan(s)) {
            return paymentIds.get();
        }
        return occurrenceId(c.tenantId(), s.standingInstructionId(), s.occurrence());
    }

    /** {@code pmt_} and 26 characters of 0-9 A-Z drawn from a SHA-256 of tenant, plan and occurrence. */
    static String occurrenceId(String tenant, String instruction, int occurrence) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((tenant + "|" + instruction + "|" + occurrence).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
            StringBuilder b = new StringBuilder("pmt_");
            for (int i = 0; i < 26; i++) {
                b.append(alphabet.charAt((d[i] & 0xff) % alphabet.length()));
            }
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private PaymentCase toOwnAccount(StartPayment c) {
        rejectOverseas(c);
        if (isBlank(c.creditorAccountId()) || c.creditorAccount() != null) {
            throw new PaymentFailure("VALIDATION_FAILED", "This payment type pays one of your accounts: send creditorAccountId only.");
        }
        if (accounts.ownedAccount(c.tenantId(), c.customerId(), c.creditorAccountId()).isEmpty()) {
            throw new PaymentFailure("ACCOUNT_NOT_OWNED", "An own transfer goes to one of your own accounts.");
        }
        if (c.debtorAccountId().equals(c.creditorAccountId())) {
            throw new PaymentFailure("SAME_ACCOUNT", "Choose a different account to pay into.");
        }
        return PaymentCase.open(c.tenantId(), idFor(c), c.customerId(), c.paymentType(), c.debtorAccountId(),
                c.creditorAccountId(), c.amount(), c.remittanceInformation(), c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
    }

    /**
     * The typed values are already bounded and trimmed ({@link ExternalCreditor}). Whether the bank is a FAST participant and
     * the account number fits its format is checked in the process (pay-account-validation-v1), not here.
     */
    private ExternalCreditor otherBankPayee(StartPayment c) {
        rejectOverseas(c);
        if (c.creditorAccountId() != null || c.creditorAccount() == null) {
            throw new PaymentFailure("VALIDATION_FAILED",
                    "This payment type pays an account at another bank: send creditorAccount with accountNumber, bankCode and name.");
        }
        return names.named(c);
    }

    private PaymentCase toOtherBank(StartPayment c, ExternalCreditor to) {
        return PaymentCase.open(c.tenantId(), idFor(c), c.customerId(), c.paymentType(), c.debtorAccountId(),
                to.accountNumber(), to.bankCode(), to.name(), c.payeeId(), c.amount(), c.remittanceInformation(),
                c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
    }

    /**
     * A PayNow proxy or a scanned QR is paid by the lookup the customer confirmed (#437): no account is typed. The lookup is checked
     * against the order by payments (same party, same QR payload, amount and reference the QR fixes), and confirmed in the process.
     */
    private PaymentCase toProxy(StartPayment c) {
        rejectOverseas(c);
        if (isBlank(c.proxyLookupId()) || c.creditorAccountId() != null || c.creditorAccount() != null) {
            throw new PaymentFailure("VALIDATION_FAILED", "This payment type pays a PayNow proxy or QR: send proxyLookupId and no account.");
        }
        // A QR code is a new payee each time, so a saved payee named with one is not kept. Its reference is set when the payload is stored.
        String payeeId = isBlank(c.qrPayload()) ? c.payeeId() : null;
        return PaymentCase.openProxy(c.tenantId(), idFor(c), c.customerId(), c.paymentType(), c.debtorAccountId(),
                c.proxyLookupId().trim(), null, payeeId, c.amount(), c.remittanceInformation(),
                c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
    }

    /**
     * A bill payment (#310): the biller and the customer's reference, no account. Whether the biller exists and the reference fits its
     * format and check digit is decided by payments when the order is created, from its directory; a refusal ends the case.
     */
    private PaymentCase toBiller(StartPayment c) {
        rejectOverseas(c);
        if (isBlank(c.billerCode()) || isBlank(c.billReference()) || c.creditorAccountId() != null || c.creditorAccount() != null
                || c.proxyLookupId() != null) {
            throw new PaymentFailure("VALIDATION_FAILED", "This payment type pays a biller: send billerCode and billReference and no account.");
        }
        return PaymentCase.openBiller(c.tenantId(), idFor(c), c.customerId(), c.paymentType(), c.debtorAccountId(),
                c.billerCode().trim(), c.billReference().trim(), c.amount(), c.remittanceInformation(), c.endToEndId(),
                UUID.randomUUID().toString(), clock.instant());
    }

    /**
     * An overseas beneficiary (M6, #334, #335): {@code creditorAccount.kind=OVERSEAS}, no account id, no other creditor. Payments checks the
     * corridor, the route, the quote and what the beneficiary must carry when the order is created; a refusal there ends the case. What this
     * method makes sure of is that the case keeps the beneficiary's name, bank and country where screening reads them.
     */
    private OverseasCreditor overseasPayee(StartPayment c) {
        OverseasCreditor to = c.overseas();
        if (to == null || c.creditorAccountId() != null || c.creditorAccount() != null || c.proxyLookupId() != null
                || c.billerCode() != null || overseas == null) {
            throw new PaymentFailure("CREDITOR_KIND_NOT_ALLOWED",
                    "This payment type pays an overseas beneficiary: send creditorAccount with kind OVERSEAS and no other creditor.");
        }
        if (c.schedule() != null && !c.schedule().isEmpty()) {
            throw new PaymentFailure("SCHEDULE_NOT_ALLOWED", "An overseas payment is made now, on the rate the customer confirmed.");
        }
        if (binder == null) {
            throw new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException("no creditor binder is configured", null);
        }
        return names.named(c.tenantId(), c.customerId(), to);
    }

    private PaymentCase toOverseas(StartPayment c, PaymentTypeCatalog.Settings type, OverseasCreditor to) {
        // The digest is made once, here, over exactly what is stored and sent on; nothing downstream normalises or re-reads it. No key means
        // no digest, and the payment is not started (503): there is no fallback to a plain account binding.
        // The full name is already in, so the digest, the sealed case, screening and the order all have it (#744).
        String paymentId = idFor(c);
        OverseasCreditor bound = to.withCreditorRef(binder.bind(c.tenantId(), paymentId, c.paymentType(), to));
        return PaymentCase.openOverseas(c.tenantId(), paymentId, c.customerId(), c.paymentType(), c.debtorAccountId(), type.route(), bound,
                overseas.write(bound), c.amount(), c.remittanceInformation(), c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
    }

    private static void rejectOverseas(StartPayment c) {
        if (c.overseas() != null) {
            throw new PaymentFailure("CREDITOR_KIND_NOT_ALLOWED", "This payment type does not pay an overseas beneficiary.");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    @Override
    public PaymentCase get(String tenantId, String customerId, String paymentId) {
        return cases.find(tenantId, paymentId).filter(p -> customerId == null || customerId.equals(p.customerId()))
                .orElseThrow(() -> new CaseNotFound(paymentId));
    }

    @Override
    public void recordLimit(String tenantId, String paymentId, String decisionId, String outcome, Money dailyLimit,
                            Money projectedDailyTotal) {
        PaymentCase current = cases.find(tenantId, paymentId).orElseThrow(() -> new CaseNotFound(paymentId));
        LimitDecision.Detail detail = detail(current, dailyLimit, projectedDailyTotal);
        // The outcome is what the process routed on; the log says which version of the rule set and which rule produced it.
        LimitDecision decision = Optional.ofNullable(decisionId).flatMap(id -> decisions.byDecisionId(tenantId, id))
                .map(logged -> new LimitDecision(logged.ruleSet(), logged.ruleSetVersion(), outcome, logged.ruleId(), detail))
                .orElse(new LimitDecision(LIMIT_RULE_SET, 0, outcome, null, detail));
        cases.update(current.withLimitDecision(decision));
    }

    /** Used today is the day's total without this payment; the day ends at the next midnight in the bank's time zone. */
    private LimitDecision.Detail detail(PaymentCase c, Money dailyLimit, Money projectedDailyTotal) {
        if (dailyLimit == null || projectedDailyTotal == null
                || !dailyLimit.currency().equals(projectedDailyTotal.currency())) {
            return null;
        }
        return new LimitDecision.Detail(dailyLimit, withoutThisPayment(projectedDailyTotal, c), nextReset());
    }

    private static Money withoutThisPayment(Money projectedDailyTotal, PaymentCase c) {
        Money used = projectedDailyTotal.minus(c.amount());
        return used.isNegative() ? Money.zero(used.currency().getCurrencyCode()) : used;
    }

    private Instant nextReset() {
        return clock.instant().atZone(limitZone).toLocalDate().plusDays(1).atStartOfDay(limitZone).toInstant();
    }

    @Override
    public LimitRefusal recordLimitRefusal(String tenantId, String paymentId, String reasonCode, String reasonMessage, Money dailyLimit,
                                           Money perPaymentLimit, Money projectedDailyTotal, LimitPosition position) {
        PaymentCase current = cases.find(tenantId, paymentId).orElseThrow(() -> new CaseNotFound(paymentId));
        Money ordersToday = projectedDailyTotal == null || !projectedDailyTotal.currency().equals(current.amount().currency()) ? null
                : withoutThisPayment(projectedDailyTotal, current);
        LimitRefusal refusal = LimitRefusal.of(reasonCode, reasonMessage, current.amount(),
                new LimitRefusal.RuleLimits(dailyLimit, perPaymentLimit, ordersToday), position);
        if (current.limitDecision() != null) {
            LimitRefusal.Figures f = refusal.figures();
            // Without figures the rule set's own limit must not stay behind: it is not the one that refused.
            cases.update(current.withLimitDecision(current.limitDecision().withDetail(f == null ? null
                    : new LimitDecision.Detail(f.daily(), f.used(), nextReset(), f.perPayment(), f.sendable(), f.ownLimit()))));
        }
        return refusal;
    }

    @Override
    public void finish(String tenantId, String paymentId, String status, String reasonCode, String reasonMessage, String holdId,
                       String journalId) {
        PaymentCase current = cases.find(tenantId, paymentId).orElseThrow(() -> new CaseNotFound(paymentId));
        if (current.isFinished()) {
            return;
        }
        Clock c = clock;
        cases.update("COMPLETED".equals(status) ? current.completed(holdId, journalId, c.instant())
                : current.rejected(reasonCode, reasonMessage, c.instant()));
    }
}
