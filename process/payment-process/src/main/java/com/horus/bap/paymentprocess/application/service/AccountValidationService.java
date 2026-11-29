package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.AccountFacts;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Coordinates ledger/customer lookups, hard validation checks, and rule result assembly for {@code pay-account-validation-v1}. */
public class AccountValidationService implements AccountValidationSteps {

    private final LedgerGateway ledger;
    private final CustomerGateway customers;
    private final LimitDecisionLookup decisions;

    public AccountValidationService(LedgerGateway ledger, CustomerGateway customers, LimitDecisionLookup decisions) {
        this.ledger = ledger;
        this.customers = customers;
        this.decisions = decisions;
    }

    @Override
    public AccountFactsView fetchAccountFacts(String tenantId, String accountId) {
        return ledger.accountFacts(tenantId, accountId)
                .map(AccountValidationService::toAccountView)
                .orElseGet(() -> AccountFactsView.notFound(accountId));
    }

    @Override
    public AccountRelationshipView fetchAccountRelationship(String tenantId, String partyId, String accountId) {
        var rel = customers.accountRelationship(tenantId, partyId, accountId);
        return new AccountRelationshipView(
                rel.linked(),
                nonNull(rel.relationshipType()),
                nonNull(rel.mandateType()),
                rel.canDebit());
    }

    @Override
    public HardCheckView checkDebitHardRules(boolean linked, String status, String restrictions,
                                             String accountCurrency, String requestedCurrency,
                                             String debtorAccountId, String creditorAccountId) {
        if (!linked) {
            return new HardCheckView(false, "ACCOUNT_NOT_OWNED");
        }
        String statusCode = debitStatusFailure(status, restrictions);
        if (statusCode != null) {
            return new HardCheckView(false, statusCode);
        }
        if (isNotBlank(requestedCurrency) && isNotBlank(accountCurrency)
                && !requestedCurrency.equalsIgnoreCase(accountCurrency)) {
            return new HardCheckView(false, "CURRENCY_MISMATCH");
        }
        if (isNotBlank(debtorAccountId) && debtorAccountId.equals(creditorAccountId)) {
            return new HardCheckView(false, "SAME_ACCOUNT");
        }
        return new HardCheckView(true, "OK");
    }

    @Override
    public SubprocessResult buildResult(String tenantId, String stage, String hardReasonCode,
                                        String accountDecisionId, String accountOutcome, String accountReasonCode,
                                        String payeeDecisionId, String payeeOutcome, String payeeReasonCode,
                                        String payeeConfirmationMode,
                                        String debitCurrency,
                                        boolean creditFound, String creditStatus, String creditRestrictions,
                                        String creditCurrency, String creditorAccountId, String creditorName) {
        List<StageDecision> applied = collectDecisions(tenantId, accountDecisionId, payeeDecisionId);
        Map<String, Object> baseFacts = isNotBlank(debitCurrency)
                ? Map.of("debitAccountCurrency", debitCurrency)
                : Map.of();

        if ("DEBIT_NOT_FOUND".equals(stage)) {
            return SubprocessResult.refused("REJECTED", "ACCOUNT_NOT_FOUND", List.of(), Map.of());
        }
        if ("HARD_CHECK".equals(stage)) {
            return SubprocessResult.refused("REJECTED", defaultCode(hardReasonCode, "ACCOUNT_NOT_ACTIVE"), List.of(), baseFacts);
        }
        if ("ACCOUNT_RULE".equals(stage) || ("REJECTED".equals(accountOutcome) && isBlank(payeeDecisionId))) {
            return SubprocessResult.refused("REJECTED", defaultCode(accountReasonCode, "ACCOUNT_NOT_ELIGIBLE"), applied, baseFacts);
        }
        if ("PAYEE_RULE".equals(stage) || "REJECTED".equals(payeeOutcome)) {
            return SubprocessResult.refused("REJECTED", defaultCode(payeeReasonCode, "PAYEE_NOT_CONFIRMED"), applied, baseFacts);
        }
        String creditFailure = creditorFailure(creditFound, creditStatus, creditRestrictions, creditCurrency, debitCurrency);
        if (creditFailure != null) {
            return SubprocessResult.refused("REJECTED", creditFailure, applied, baseFacts);
        }

        Map<String, Object> creditorResolved = Map.of(
                "accountId", nonNull(creditorAccountId),
                "bankCode", "HORUSSGSG",
                "onUs", true,
                "currency", isNotBlank(creditCurrency) ? creditCurrency : nonNull(debitCurrency));
        String maskedName = resolveMaskedName(payeeConfirmationMode, creditorName, creditorAccountId);
        Map<String, Object> facts = Map.of(
                "creditorResolved", creditorResolved,
                "payeeNameMasked", maskedName,
                "debitAccountCurrency", nonNull(debitCurrency));
        return SubprocessResult.ok("VALID", applied, facts);
    }

    private List<StageDecision> collectDecisions(String tenantId, String... decisionIds) {
        List<StageDecision> out = new ArrayList<>();
        for (String id : decisionIds) {
            if (isNotBlank(id)) {
                decisions.byDecisionId(tenantId, id)
                        .map(d -> new StageDecision(d.ruleSet(), d.ruleSetVersion(), d.ruleId()))
                        .ifPresent(out::add);
            }
        }
        return List.copyOf(out);
    }

    private static String debitStatusFailure(String status, String restrictions) {
        if ("DORMANT".equalsIgnoreCase(status)) {
            return "ACCOUNT_DORMANT";
        }
        if (isNotBlank(restrictions) || "FROZEN".equalsIgnoreCase(status) || "RESTRICTED".equalsIgnoreCase(status)) {
            return "ACCOUNT_RESTRICTED";
        }
        if (!"ACTIVE".equalsIgnoreCase(status)) {
            return "ACCOUNT_NOT_ACTIVE";
        }
        return null;
    }

    private static String creditorFailure(boolean found, String status, String restrictions,
                                          String creditCurrency, String debitCurrency) {
        if (!found) {
            return "CREDITOR_ACCOUNT_INVALID";
        }
        if (!"ACTIVE".equalsIgnoreCase(status) || isNotBlank(restrictions)) {
            return "CREDITOR_CANNOT_RECEIVE";
        }
        if (isNotBlank(debitCurrency) && isNotBlank(creditCurrency)
                && !debitCurrency.equalsIgnoreCase(creditCurrency)) {
            return "CURRENCY_MISMATCH";
        }
        return null;
    }

    private static String resolveMaskedName(String confirmationMode, String creditorName, String accountId) {
        if ("NONE".equals(confirmationMode)) {
            return "";
        }
        if (isNotBlank(creditorName)) {
            return maskName(creditorName.trim());
        }
        if (isNotBlank(accountId) && accountId.length() > 4) {
            return "***" + accountId.substring(accountId.length() - 4);
        }
        return "***";
    }

    private static String maskName(String fullName) {
        String[] parts = fullName.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            String p = parts[i];
            sb.append(p.charAt(0)).append("***");
        }
        return sb.toString();
    }

    private static AccountFactsView toAccountView(AccountFacts f) {
        return new AccountFactsView(
                true,
                nonNull(f.accountId()),
                nonNull(f.partyId()),
                nonNull(f.currency()),
                nonNull(f.status()),
                nonNull(f.productCode()),
                AccountValidationSteps.joinRestrictions(f.restrictions()));
    }

    private static String defaultCode(String code, String fallback) {
        return isNotBlank(code) ? code : fallback;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static boolean isNotBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
