package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory.OwnedAccount;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.OtherBankAccount;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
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

    public PaymentService(CaseStore cases, ProcessLauncher launcher, AccountDirectory accounts, LimitDecisionLookup decisions,
                          Supplier<String> paymentIds, Clock clock, ZoneId limitZone, PaymentTypeCatalog types) {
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
    public PaymentCase start(StartPayment c) {
        PaymentTypeCatalog.Settings type = types.find(c.paymentType()).orElseThrow(
                () -> new PaymentFailure("PAYMENT_TYPE_INACTIVE", "Payment type " + c.paymentType() + " is not active."));
        List<OwnedAccount> owned = accounts.accountsOf(c.tenantId(), c.customerId());
        OwnedAccount debtor = owned.stream().filter(a -> a.accountId().equals(c.debtorAccountId())).findFirst()
                .orElseThrow(() -> new PaymentFailure("ACCOUNT_NOT_OWNED", "The account to pay from is not one of your accounts."));
        PaymentCase created = switch (type.creditor()) {
            case OWN_ACCOUNT -> toOwnAccount(c, owned);
            case OTHER_BANK_ACCOUNT -> toOtherBank(c);
        };
        if (!debtor.currency().equals(c.amount().currency().getCurrencyCode())) {
            throw new PaymentFailure("CURRENCY_MISMATCH", "The amount is not in the currency of the account to pay from.");
        }
        cases.insert(created);
        String instanceId = launcher.start(created);
        cases.setInstanceId(c.tenantId(), created.paymentId(), instanceId);
        return created;
    }

    private PaymentCase toOwnAccount(StartPayment c, List<OwnedAccount> owned) {
        if (isBlank(c.creditorAccountId()) || c.creditorAccount() != null) {
            throw new PaymentFailure("VALIDATION_FAILED", "This payment type pays one of your accounts: send creditorAccountId only.");
        }
        if (owned.stream().noneMatch(a -> a.accountId().equals(c.creditorAccountId()))) {
            throw new PaymentFailure("ACCOUNT_NOT_OWNED", "An own transfer goes to one of your own accounts.");
        }
        if (c.debtorAccountId().equals(c.creditorAccountId())) {
            throw new PaymentFailure("SAME_ACCOUNT", "Choose a different account to pay into.");
        }
        return PaymentCase.open(c.tenantId(), paymentIds.get(), c.customerId(), c.paymentType(), c.debtorAccountId(),
                c.creditorAccountId(), c.amount(), c.remittanceInformation(), c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
    }

    /** The bank code and the account format are checked in the process (pay-account-validation-v1), not here. */
    private PaymentCase toOtherBank(StartPayment c) {
        OtherBankAccount to = c.creditorAccount();
        if (c.creditorAccountId() != null || to == null || isBlank(to.accountNumber()) || isBlank(to.bankCode())
                || isBlank(to.name())) {
            throw new PaymentFailure("VALIDATION_FAILED",
                    "This payment type pays an account at another bank: send creditorAccount with accountNumber, bankCode and name.");
        }
        return PaymentCase.open(c.tenantId(), paymentIds.get(), c.customerId(), c.paymentType(), c.debtorAccountId(),
                to.accountNumber().trim(), to.bankCode().trim(), to.name().trim(), c.amount(), c.remittanceInformation(),
                c.endToEndId(), UUID.randomUUID().toString(), clock.instant());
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
        Money used = projectedDailyTotal.minus(c.amount());
        Instant resetsAt = clock.instant().atZone(limitZone).toLocalDate().plusDays(1).atStartOfDay(limitZone).toInstant();
        return new LimitDecision.Detail(dailyLimit, used.isNegative() ? Money.zero(used.currency().getCurrencyCode()) : used, resetsAt);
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
