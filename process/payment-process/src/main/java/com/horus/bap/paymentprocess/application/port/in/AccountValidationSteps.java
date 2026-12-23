package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Application steps supporting the {@code pay-account-validation-v1} subprocess. */
public interface AccountValidationSteps {

    /** Flattened account facts snapshot returned into the validation subprocess. */
    record AccountFactsView(boolean found, String accountId, String partyId, String currency,
                          String status, String productCode, String restrictions) {

        public static AccountFactsView notFound(String accountId) {
            return new AccountFactsView(false, accountId == null ? "" : accountId, "", "", "", "", "");
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("found", found);
            out.put("accountId", accountId);
            out.put("partyId", partyId);
            out.put("currency", currency);
            out.put("status", status);
            out.put("productCode", productCode);
            out.put("restrictions", restrictions);
            return Map.copyOf(out);
        }
    }

    /** Flattened party-to-account relationship and mandate facts. */
    record AccountRelationshipView(boolean linked, String relationshipType, String mandateType, boolean canDebit) {

        public Map<String, Object> toMap() {
            return Map.of(
                    "linked", linked,
                    "relationshipType", relationshipType,
                    "mandateType", mandateType,
                    "canDebit", canDebit);
        }
    }

    /** Result of synchronous hard validation checks prior to rule evaluation. */
    record HardCheckView(boolean passed, String reasonCode) {

        public Map<String, Object> toMap() {
            return Map.of("passed", passed, "reasonCode", reasonCode);
        }
    }

    /** Result of confirming a PayNow proxy lookup in {@code payments}. */
    record ProxyValidationView(boolean passed, String reasonCode, String lookupId, String payeeNameMasked) {

        public static ProxyValidationView refused(String reasonCode) {
            return new ProxyValidationView(false, reasonCode == null ? "" : reasonCode, "", "");
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("passed", passed);
            out.put("reasonCode", reasonCode);
            out.put("lookupId", lookupId);
            out.put("payeeNameMasked", payeeNameMasked);
            return Map.copyOf(out);
        }
    }

    /** Result of validating a FAST participant bank code and creditor account number format. */
    record FastValidationView(boolean passed, String reasonCode, String bankCode, boolean onUs) {

        public static FastValidationView refused(String reasonCode) {
            return new FastValidationView(false, reasonCode == null ? "" : reasonCode, "", false);
        }

        public Map<String, Object> toMap() {
            return Map.of("passed", passed, "reasonCode", reasonCode, "bankCode", bankCode, "onUs", onUs);
        }
    }

    /** Result of validating a biller code and customer bill reference. */
    record BillerValidationView(boolean passed, String reasonCode, String billerCode, String billerName,
                                String settlementMode, String settlementAccountId, String settlementBankCode) {

        public static BillerValidationView refused(String reasonCode) {
            return new BillerValidationView(false, reasonCode == null ? "" : reasonCode, "", "", "", "", "");
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("passed", passed);
            out.put("reasonCode", reasonCode);
            out.put("billerCode", billerCode);
            out.put("billerName", billerName);
            out.put("settlementMode", settlementMode);
            out.put("settlementAccountId", settlementAccountId);
            out.put("settlementBankCode", settlementBankCode);
            return Map.copyOf(out);
        }
    }

    /** Rule evaluation outputs carried into result assembly. */
    record RuleOutcomes(String accountDecisionId, String accountOutcome, String accountReasonCode,
                        String payeeDecisionId, String payeeOutcome, String payeeReasonCode,
                        String payeeConfirmationMode) {
    }

    AccountFactsView fetchAccountFacts(String tenantId, String accountId);

    AccountRelationshipView fetchAccountRelationship(String tenantId, String partyId, String accountId);

    HardCheckView checkDebitHardRules(boolean linked, String status, String restrictions,
                                      String accountCurrency, String requestedCurrency,
                                      String debtorAccountId, String creditorAccountId);

    ProxyValidationView confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId);

    FastValidationView validateFastParticipant(String tenantId, String bankCode, String accountNumber);

    BillerValidationView validateBiller(String tenantId, String billerCode, String billRef);

    SubprocessResult buildResult(String tenantId, String stage, String hardReasonCode,
                                 String accountDecisionId, String accountOutcome, String accountReasonCode,
                                 String payeeDecisionId, String payeeOutcome, String payeeReasonCode,
                                 String payeeConfirmationMode,
                                 String debitCurrency,
                                 boolean creditFound, String creditStatus, String creditRestrictions,
                                 String creditCurrency, String creditorAccountId, String creditorName);

    SubprocessResult buildProxyResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                      boolean proxyPassed, String proxyReasonCode, String proxyLookupId,
                                      String payeeNameMasked);

    /**
     * The result for an overseas beneficiary (M6): no account of this bank exists to look up and no bank list to check. Payments checks the
     * corridor, the quote and what the beneficiary must carry when the order is created, and screening reads the beneficiary's name, bank and
     * country later; here only the rule outcomes of the debit side count.
     */
    SubprocessResult buildOverseasResult(String tenantId, RuleOutcomes rules, String debitCurrency, String country);

    SubprocessResult buildFastResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                     boolean fastPassed, String fastReasonCode, String bankCode, boolean onUs,
                                     String creditorAccountId, String creditorName);

    SubprocessResult buildBillerResult(String tenantId, RuleOutcomes rules, String debitCurrency,
                                       boolean billerPassed, String billerReasonCode, String billerCode,
                                       String billerName, String settlementMode,
                                       String settlementAccountId, String settlementBankCode);

    SubprocessResult buildRecheckResult(String tenantId, String accountDecisionId, String debitCurrency,
                                        boolean checkCredit, boolean creditFound, String creditStatus,
                                        String creditRestrictions, String creditCurrency,
                                        String creditorAccountId, String methodKind);

    static String joinRestrictions(List<String> list) {
        return list == null || list.isEmpty() ? "" : String.join(",", list);
    }
}
