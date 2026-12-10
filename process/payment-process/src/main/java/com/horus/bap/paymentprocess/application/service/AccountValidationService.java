package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.AccountValidationSteps;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway.AccountFacts;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Biller;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.FastParticipant;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyConfirmResult;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Coordinates account facts, customer and payments lookups, hard validation checks, and rule result assembly for {@code pay-account-validation-v1}. */
public class AccountValidationService implements AccountValidationSteps {

    private static final String ON_US_BANK_CODE = "HORUSSGSG";

    private final AccountFactsGateway accounts;
    private final CustomerGateway customers;
    private final PaymentsGateway payments;
    private final LimitDecisionLookup decisions;

    public AccountValidationService(AccountFactsGateway accounts, CustomerGateway customers, PaymentsGateway payments,
                                    LimitDecisionLookup decisions) {
        this.accounts = accounts;
        this.customers = customers;
        this.payments = payments;
        this.decisions = decisions;
    }

    @Override
    public AccountFactsView fetchAccountFacts(String tenantId, String accountId) {
        return accounts.accountFacts(tenantId, accountId)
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
    public ProxyValidationView confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId) {
        if (isBlank(lookupId)) {
            return ProxyValidationView.refused("PROXY_LOOKUP_NOT_FOUND");
        }
        return switch (payments.confirmProxyLookup(tenantId, key, lookupId.trim(), paymentId)) {
            case ProxyConfirmResult.Confirmed confirmed -> {
                var lookup = confirmed.lookup();
                if ("EXPIRED".equalsIgnoreCase(lookup.status())) {
                    yield ProxyValidationView.refused("PROXY_LOOKUP_EXPIRED");
                }
                yield new ProxyValidationView(
                        true,
                        "OK",
                        nonNull(lookup.accountNumber()),
                        nonNull(lookup.bankCode()),
                        nonNull(lookup.payeeNameMasked()),
                        lookup.onUs());
            }
            case ProxyConfirmResult.Refused refused ->
                    ProxyValidationView.refused(defaultCode(refused.reasonCode(), "PROXY_LOOKUP_NOT_FOUND"));
        };
    }

    @Override
    public FastValidationView validateFastParticipant(String tenantId, String bankCode, String accountNumber) {
        if (isBlank(bankCode)) {
            return FastValidationView.refused("BANK_CODE_INVALID");
        }
        FastParticipant participant = payments.fastParticipant(tenantId, bankCode.trim()).orElse(null);
        if (participant == null || !participant.active()) {
            return FastValidationView.refused("BANK_CODE_INVALID");
        }
        if (!matchesAccountFormat(participant, accountNumber)) {
            return FastValidationView.refused("ACCOUNT_FORMAT_INVALID");
        }
        return new FastValidationView(
                true,
                "OK",
                participant.bankCode(),
                ON_US_BANK_CODE.equalsIgnoreCase(participant.bankCode()));
    }

    @Override
    public BillerValidationView validateBiller(String tenantId, String billerCode, String billRef) {
        if (isBlank(billerCode)) {
            return BillerValidationView.refused("BILLER_NOT_FOUND");
        }
        Biller biller = payments.biller(tenantId, billerCode.trim()).orElse(null);
        if (biller == null || !"ACTIVE".equalsIgnoreCase(biller.status())) {
            return BillerValidationView.refused("BILLER_NOT_FOUND");
        }
        if (isBlank(billRef) || !matchesRegex(biller.referenceRegex(), billRef.trim())) {
            return BillerValidationView.refused("BILL_REF_INVALID");
        }
        return new BillerValidationView(
                true,
                "OK",
                nonNull(biller.billerCode()),
                nonNull(biller.billerName()),
                nonNull(biller.settlementMode()),
                nonNull(biller.settlementAccountId()),
                nonNull(biller.settlementBankCode()));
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
        Map<String, Object> baseFacts = baseFacts(debitCurrency);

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
                "bankCode", ON_US_BANK_CODE,
                "onUs", true,
                "currency", isNotBlank(creditCurrency) ? creditCurrency : nonNull(debitCurrency));
        String maskedName = resolveMaskedName(payeeConfirmationMode, creditorName, creditorAccountId);
        return validResult(applied, creditorResolved, maskedName, debitCurrency);
    }

    @Override
    public SubprocessResult buildProxyResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                             boolean proxyPassed, String proxyReasonCode, String accountNumber,
                                             String bankCode, String payeeNameMasked, boolean onUs) {
        List<StageDecision> applied = collectRuleDecisions(tenantId, rules);
        if (!proxyPassed) {
            return SubprocessResult.refused("REJECTED", defaultCode(proxyReasonCode, "PROXY_LOOKUP_NOT_FOUND"),
                    applied, baseFacts(debitCurrency));
        }
        String resolvedBank = isNotBlank(bankCode) ? bankCode : (onUs ? ON_US_BANK_CODE : "");
        Map<String, Object> creditorResolved = Map.of(
                "accountId", nonNull(accountNumber),
                "bankCode", resolvedBank,
                "onUs", onUs,
                "currency", nonNull(debitCurrency));
        return validResult(applied, creditorResolved, nonNull(payeeNameMasked), debitCurrency);
    }

    @Override
    public SubprocessResult buildFastResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                            boolean fastPassed, String fastReasonCode, String bankCode, boolean onUs,
                                            String creditorAccountId, String creditorName) {
        List<StageDecision> applied = collectRuleDecisions(tenantId, rules);
        if (!fastPassed) {
            return SubprocessResult.refused("REJECTED", defaultCode(fastReasonCode, "BANK_CODE_INVALID"),
                    applied, baseFacts(debitCurrency));
        }
        Map<String, Object> creditorResolved = Map.of(
                "accountId", nonNull(creditorAccountId),
                "bankCode", nonNull(bankCode),
                "onUs", onUs,
                "currency", nonNull(debitCurrency));
        String maskedName = resolveMaskedName(rules.payeeConfirmationMode(), creditorName, creditorAccountId);
        return validResult(applied, creditorResolved, maskedName, debitCurrency);
    }

    @Override
    public SubprocessResult buildBillerResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                              boolean billerPassed, String billerReasonCode, String billerCode,
                                              String billerName, String settlementMode,
                                              String settlementAccountId, String settlementBankCode) {
        List<StageDecision> applied = collectRuleDecisions(tenantId, rules);
        if (!billerPassed) {
            return SubprocessResult.refused("REJECTED", defaultCode(billerReasonCode, "BILLER_NOT_FOUND"),
                    applied, baseFacts(debitCurrency));
        }
        boolean onUs = "ONUS".equalsIgnoreCase(settlementMode);
        Map<String, Object> creditorResolved = new LinkedHashMap<>();
        creditorResolved.put("accountId", nonNull(settlementAccountId));
        creditorResolved.put("bankCode", nonNull(settlementBankCode));
        creditorResolved.put("onUs", onUs);
        creditorResolved.put("settlementMode", nonNull(settlementMode));
        creditorResolved.put("billerCode", nonNull(billerCode));
        creditorResolved.put("currency", nonNull(debitCurrency));
        String maskedName = resolveMaskedName(rules.payeeConfirmationMode(), billerName, settlementAccountId);
        return validResult(applied, Map.copyOf(creditorResolved), maskedName, debitCurrency);
    }

    @Override
    public SubprocessResult buildRecheckResult(String tenantId, String accountDecisionId, String debitCurrency,
                                               boolean checkCredit, boolean creditFound, String creditStatus,
                                               String creditRestrictions, String creditCurrency,
                                               String creditorAccountId, String methodKind) {
        List<StageDecision> applied = collectDecisions(tenantId, accountDecisionId);
        Map<String, Object> baseFacts = baseFacts(debitCurrency);
        if (checkCredit) {
            String creditFailure = creditorFailure(creditFound, creditStatus, creditRestrictions, creditCurrency, debitCurrency);
            if (creditFailure != null) {
                return SubprocessResult.refused("REJECTED", creditFailure, applied, baseFacts);
            }
        }
        Map<String, Object> creditorResolved = Map.of(
                "accountId", nonNull(creditorAccountId),
                "bankCode", checkCredit ? ON_US_BANK_CODE : "",
                "onUs", checkCredit,
                "currency", checkCredit && isNotBlank(creditCurrency) ? creditCurrency : nonNull(debitCurrency));
        return validResult(applied, creditorResolved, "", debitCurrency);
    }

    private List<StageDecision> collectRuleDecisions(String tenantId, RuleOutcomes rules) {
        return collectDecisions(tenantId, rules.accountDecisionId(), rules.payeeDecisionId());
    }

    private static Map<String, Object> baseFacts(String debitCurrency) {
        return isNotBlank(debitCurrency) ? Map.of("debitAccountCurrency", debitCurrency) : Map.of();
    }

    private static SubprocessResult validResult(List<StageDecision> applied, Map<String, Object> creditorResolved,
                                              String maskedName, String debitCurrency) {
        Map<String, Object> facts = Map.of(
                "creditorResolved", creditorResolved,
                "payeeNameMasked", nonNull(maskedName),
                "debitAccountCurrency", nonNull(debitCurrency));
        return SubprocessResult.ok("VALID", applied, facts);
    }

    private static boolean matchesAccountFormat(FastParticipant participant, String accountNumber) {
        if (isBlank(accountNumber)) {
            return false;
        }
        String trimmed = accountNumber.trim();
        int len = trimmed.length();
        if (participant.minLength() > 0 && len < participant.minLength()) {
            return false;
        }
        if (participant.maxLength() > 0 && len > participant.maxLength()) {
            return false;
        }
        return matchesRegex(participant.accountFormatRegex(), trimmed);
    }

    private static boolean matchesRegex(String regex, String value) {
        if (isBlank(regex)) {
            return true;
        }
        try {
            return Pattern.compile(regex).matcher(value).matches();
        } catch (PatternSyntaxException e) {
            return false;
        }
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
