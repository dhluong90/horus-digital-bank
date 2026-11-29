package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.application.port.in.FundsReservationSteps;
import com.horus.bap.paymentprocess.application.port.in.NotifySteps;
import com.horus.bap.paymentprocess.application.port.in.PostingSteps;
import com.horus.bap.paymentprocess.application.port.in.RailOnUsSteps;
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
        return accountFactsAdapter("ledger.debitAccountFacts", "debit-facts", steps);
    }

    /** Remote step fetching creditor account facts for {@code pay-account-validation-v1}. */
    public static ServiceAdapter creditAccountFacts(AccountValidationSteps steps) {
        return accountFactsAdapter("ledger.creditAccountFacts", "credit-facts", steps);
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

    /** Remote step placing a ledger hold for {@code pay-funds-reservation-v1}. */
    public static ServiceAdapter reserveFunds(FundsReservationSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "ledger.reserveFunds";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                Map<String, Object> in = call.inputs();
                String key = ProcessStepSupport.stepKey(call, "pay-funds-reservation-v1", "hold");
                SubprocessResult result = steps.reserveFunds(
                        ProcessStepSupport.tenantId(call),
                        key,
                        ProcessStepSupport.str(in, "paymentId"),
                        ProcessStepSupport.str(in, "debtorAccountId"),
                        ProcessStepSupport.money(in, "currency", "amountMinor"));
                return AdapterResult.completed(result.toMap());
            }
        };
    }

    /** Remote step re-checking creditor status in ledger for {@code pay-rail-onus-v1}. */
    public static ServiceAdapter onUsCreditRecheck(RailOnUsSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "ledger.onusCreditRecheck";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-rail-onus-v1", "credit-recheck");
                Map<String, Object> in = call.inputs();
                int occurrence = ProcessStepSupport.integer(in, "occurrence", 1);
                SubprocessResult result = steps.executeOnUs(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "uetr"),
                        occurrence,
                        ProcessStepSupport.str(in, "creditorAccountId"),
                        ProcessStepSupport.str(in, "currency"));
                return AdapterResult.completed(result.toMap());
            }
        };
    }

    /** Remote step capturing/posting funds against a posting scheme for {@code pay-posting-v1}. */
    public static ServiceAdapter postPayment(PostingSteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "ledger.postPayment";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                String key = ProcessStepSupport.stepKey(call, "pay-posting-v1", "post");
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.post(
                        ProcessStepSupport.tenantId(call),
                        key,
                        ProcessStepSupport.str(in, "paymentType"),
                        ProcessStepSupport.str(in, "holdId"),
                        ProcessStepSupport.str(in, "postingScheme"),
                        ProcessStepSupport.str(in, "creditorAccountId"));
                return AdapterResult.completed(result.toMap());
            }
        };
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
