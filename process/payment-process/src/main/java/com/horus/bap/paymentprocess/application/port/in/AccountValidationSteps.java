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

    AccountFactsView fetchAccountFacts(String tenantId, String accountId);

    AccountRelationshipView fetchAccountRelationship(String tenantId, String partyId, String accountId);

    HardCheckView checkDebitHardRules(boolean linked, String status, String restrictions,
                                      String accountCurrency, String requestedCurrency,
                                      String debtorAccountId, String creditorAccountId);

    SubprocessResult buildResult(String tenantId, String stage, String hardReasonCode,
                                 String accountDecisionId, String accountOutcome, String accountReasonCode,
                                 String payeeDecisionId, String payeeOutcome, String payeeReasonCode,
                                 String payeeConfirmationMode,
                                 String debitCurrency,
                                 boolean creditFound, String creditStatus, String creditRestrictions,
                                 String creditCurrency, String creditorAccountId, String creditorName);

    static String joinRestrictions(List<String> list) {
        return list == null || list.isEmpty() ? "" : String.join(",", list);
    }
}
