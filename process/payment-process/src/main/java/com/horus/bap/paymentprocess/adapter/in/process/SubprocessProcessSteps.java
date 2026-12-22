package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps.RuleOutcomes;
import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.application.port.in.NotifySteps;
import com.horus.bap.paymentprocess.application.port.in.RepairStubSteps;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.util.Map;

/** Process adapters and local handlers wiring reusable payment subprocesses to application ports. */
public final class SubprocessProcessSteps {

    private SubprocessProcessSteps() {
    }

    /** Local step returning the standard skipped {@link SubprocessResult} when {@code stageEnabled} is false. */
    public static ServiceTaskHandler skipped() {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "subprocess.skipped";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                return HandlerResult.completed(SubprocessResult.skipped().toMap());
            }
        };
    }

    /** Remote step calling the customer service for party payment facts. */
    public static ServiceAdapter partyFacts(EligibilitySteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "customer.partyFacts";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-eligibility-v1", "party-facts");
                Map<String, Object> in = call.inputs();
                var view = steps.fetchPartyFacts(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "partyId"),
                        ProcessStepSupport.str(in, "channel"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Local step assembling the canonical eligibility {@link SubprocessResult}. */
    public static ServiceTaskHandler eligibilityResult(EligibilitySteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "eligibility.buildResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildEligibilityResult(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.bool(in, "found", false),
                        ProcessStepSupport.str(in, "decisionId"),
                        ProcessStepSupport.str(in, "outcome"),
                        ProcessStepSupport.str(in, "reasonCode"),
                        ProcessStepSupport.str(in, "segment"),
                        ProcessStepSupport.str(in, "kycState"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Remote step fetching debit account facts for {@code pay-account-validation-v1}. */
    public static ServiceAdapter debitAccountFacts(AccountValidationSteps steps) {
        return accountFactsAdapter("payments.debitAccountFacts", "debit-facts", steps);
    }

    /** Remote step fetching creditor account facts for {@code pay-account-validation-v1}. */
    public static ServiceAdapter creditAccountFacts(AccountValidationSteps steps) {
        return accountFactsAdapter("payments.creditAccountFacts", "credit-facts", steps);
    }

    private static ServiceAdapter accountFactsAdapter(String adapterName, String stepName, AccountValidationSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return adapterName;
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-account-validation-v1", stepName);
                var view = steps.fetchAccountFacts(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(call.inputs(), "accountId"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Remote step fetching party-to-account relationship and mandate for {@code pay-account-validation-v1}. */
    public static ServiceAdapter accountRelationship(AccountValidationSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "customer.accountRelationship";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-account-validation-v1", "mandate");
                Map<String, Object> in = call.inputs();
                var view = steps.fetchAccountRelationship(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "partyId"),
                        ProcessStepSupport.str(in, "accountId"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Local step evaluating synchronous debit hard validation checks. */
    public static ServiceTaskHandler checkDebitHardRules(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.checkDebitHardRules";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                var view = steps.checkDebitHardRules(
                        ProcessStepSupport.bool(in, "linked", false),
                        ProcessStepSupport.str(in, "status"),
                        ProcessStepSupport.str(in, "restrictions"),
                        ProcessStepSupport.str(in, "accountCurrency"),
                        ProcessStepSupport.str(in, "requestedCurrency"),
                        ProcessStepSupport.str(in, "debtorAccountId"),
                        ProcessStepSupport.str(in, "creditorAccountId"));
                return HandlerResult.completed(view.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for {@code pay-account-validation-v1}. */
    public static ServiceTaskHandler validationResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildResult(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "stage"),
                        ProcessStepSupport.str(in, "hardReasonCode"),
                        ProcessStepSupport.str(in, "accountDecisionId"),
                        ProcessStepSupport.str(in, "accountOutcome"),
                        ProcessStepSupport.str(in, "accountReasonCode"),
                        ProcessStepSupport.str(in, "payeeDecisionId"),
                        ProcessStepSupport.str(in, "payeeOutcome"),
                        ProcessStepSupport.str(in, "payeeReasonCode"),
                        ProcessStepSupport.str(in, "payeeConfirmationMode"),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.bool(in, "creditFound", false),
                        ProcessStepSupport.str(in, "creditStatus"),
                        ProcessStepSupport.str(in, "creditRestrictions"),
                        ProcessStepSupport.str(in, "creditCurrency"),
                        ProcessStepSupport.str(in, "creditorAccountId"),
                        ProcessStepSupport.str(in, "creditorName"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Remote step confirming a PayNow proxy lookup once in {@code payments} for {@code pay-account-validation-v1}. */
    public static ServiceAdapter confirmProxyLookup(AccountValidationSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "payments.confirmProxyLookup";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                String key = ProcessStepSupport.stepKey(call, "pay-account-validation-v1", "proxy");
                Map<String, Object> in = call.inputs();
                var view = steps.confirmProxyLookup(
                        ProcessStepSupport.tenantId(call),
                        key,
                        ProcessStepSupport.str(in, "lookupId"),
                        ProcessStepSupport.str(in, "paymentId"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Remote step validating a FAST participant bank code and account format for {@code pay-account-validation-v1}. */
    public static ServiceAdapter fastParticipant(AccountValidationSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "payments.fastParticipant";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-account-validation-v1", "bank-code");
                Map<String, Object> in = call.inputs();
                var view = steps.validateFastParticipant(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "bankCode"),
                        ProcessStepSupport.str(in, "accountNumber"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** The reference as a variable when a caller passes one (a test or a direct call), else from the case, so a process variable need not hold it. */
    private static String billRef(com.horus.bap.paymentprocess.application.port.out.BillReferences references, AdapterCall call,
                                  Map<String, Object> in) {
        String given = ProcessStepSupport.str(in, "billRef");
        if (given != null && !given.isBlank()) {
            return given;
        }
        return references.find(ProcessStepSupport.tenantId(call), ProcessStepSupport.str(in, "paymentId")).orElse(null);
    }

    /** Remote step validating a registered biller and bill reference for {@code pay-account-validation-v1}. */
    public static ServiceAdapter biller(AccountValidationSteps steps,
                                        com.horus.bap.paymentprocess.application.port.out.BillReferences references) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "payments.biller";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-account-validation-v1", "biller");
                Map<String, Object> in = call.inputs();
                var view = steps.validateBiller(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "billerCode"),
                        billRef(references, call, in));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for proxy-based validation. */
    public static ServiceTaskHandler validationProxyResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildProxyResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildProxyResult(
                        ProcessStepSupport.tenantId(call),
                        ruleOutcomes(in),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.bool(in, "proxyPassed", false),
                        ProcessStepSupport.str(in, "proxyReasonCode"),
                        ProcessStepSupport.str(in, "proxyLookupId"),
                        ProcessStepSupport.str(in, "proxyPayeeNameMasked"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for an overseas beneficiary (M6). */
    public static ServiceTaskHandler validationOverseasResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildOverseasResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildOverseasResult(
                        ProcessStepSupport.tenantId(call),
                        ruleOutcomes(in),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.str(in, "creditorCountry"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for FAST bank-code validation. */
    public static ServiceTaskHandler validationFastResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildFastResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildFastResult(
                        ProcessStepSupport.tenantId(call),
                        ruleOutcomes(in),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.bool(in, "fastPassed", false),
                        ProcessStepSupport.str(in, "fastReasonCode"),
                        ProcessStepSupport.str(in, "fastBankCode"),
                        ProcessStepSupport.bool(in, "fastOnUs", false),
                        ProcessStepSupport.str(in, "creditorAccountId"),
                        ProcessStepSupport.str(in, "creditorName"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for biller validation. */
    public static ServiceTaskHandler validationBillerResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildBillerResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildBillerResult(
                        ProcessStepSupport.tenantId(call),
                        ruleOutcomes(in),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.bool(in, "billerPassed", false),
                        ProcessStepSupport.str(in, "billerReasonCode"),
                        ProcessStepSupport.str(in, "billerCode"),
                        ProcessStepSupport.str(in, "billerName"),
                        ProcessStepSupport.str(in, "settlementMode"),
                        ProcessStepSupport.str(in, "settlementAccountId"),
                        ProcessStepSupport.str(in, "settlementBankCode"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for {@code scope == RECHECK}. */
    public static ServiceTaskHandler validationRecheckResult(AccountValidationSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "validation.buildRecheckResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildRecheckResult(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "accountDecisionId"),
                        ProcessStepSupport.str(in, "debitCurrency"),
                        ProcessStepSupport.bool(in, "checkCredit", false),
                        ProcessStepSupport.bool(in, "creditFound", false),
                        ProcessStepSupport.str(in, "creditStatus"),
                        ProcessStepSupport.str(in, "creditRestrictions"),
                        ProcessStepSupport.str(in, "creditCurrency"),
                        ProcessStepSupport.str(in, "creditorAccountId"),
                        ProcessStepSupport.str(in, "methodKind"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    private static RuleOutcomes ruleOutcomes(Map<String, Object> in) {
        return new RuleOutcomes(
                ProcessStepSupport.str(in, "accountDecisionId"),
                ProcessStepSupport.str(in, "accountOutcome"),
                ProcessStepSupport.str(in, "accountReasonCode"),
                ProcessStepSupport.str(in, "payeeDecisionId"),
                ProcessStepSupport.str(in, "payeeOutcome"),
                ProcessStepSupport.str(in, "payeeReasonCode"),
                ProcessStepSupport.str(in, "payeeConfirmationMode"));
    }

    /** Remote step dispatching a payer alert for {@code pay-notify-v1}. */
    public static ServiceAdapter sendAlert(NotifySteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "customer.sendAlert";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                String key = ProcessStepSupport.stepKey(call, "pay-notify-v1", "alert");
                Map<String, Object> in = call.inputs();
                String alertId = steps.sendAlert(
                        ProcessStepSupport.tenantId(call),
                        key,
                        ProcessStepSupport.str(in, "partyId"),
                        ProcessStepSupport.str(in, "channel"),
                        ProcessStepSupport.str(in, "event"),
                        ProcessStepSupport.str(in, "template"),
                        ProcessStepSupport.str(in, "message"),
                        ProcessStepSupport.money(in, "currency", "amountMinor"),
                        ProcessStepSupport.str(in, "payeeNameMasked"),
                        ProcessStepSupport.str(in, "paymentId"));
                return AdapterResult.completed(Map.of("alertId", alertId == null ? "" : alertId));
            }
        };
    }

    /** Local step assembling canonical {@link SubprocessResult} for {@code pay-notify-v1}. */
    public static ServiceTaskHandler notifyResult(NotifySteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "notify.buildResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildResult(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.bool(in, "sent", false),
                        ProcessStepSupport.str(in, "decisionId"),
                        ProcessStepSupport.str(in, "alertId"),
                        ProcessStepSupport.str(in, "channel"),
                        ProcessStepSupport.str(in, "template"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }

    /** Local step parking an unexpected subprocess outcome in the repair stub. */
    public static ServiceTaskHandler repairStub(RepairStubSteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "case.repairStub";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                Map<String, Object> out = steps.parkForRepair(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "paymentId"),
                        ProcessStepSupport.str(in, "stage"));
                return HandlerResult.completed(out);
            }
        };
    }
}
