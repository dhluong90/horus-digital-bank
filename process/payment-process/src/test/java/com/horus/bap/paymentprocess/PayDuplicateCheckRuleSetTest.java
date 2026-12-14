package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-duplicate-check.yaml")
class PayDuplicateCheckRuleSetTest {

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly("DUP-OWN-ACCOUNT-EXEMPT", "DUP-NOT-FOUND", "DUP-CONFIRM-REQUIRED",
                "DUP-DEFAULT-PROCEED");
    }

    @Test
    void aRepeatedS250PayNowPaymentNeedsConfirmation(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("paymentType", "SG_P2P", "duplicateFound", true));
        assertThat(r.matchedRuleIds()).containsExactly("DUP-CONFIRM-REQUIRED");
        assertThat(r.output("outcome", String.class)).isEqualTo("CONFIRM_REQUIRED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("DUPLICATE_SUSPECTED");
    }

    @Test
    void aTransferBetweenOwnAccountsIsNeverFlagged(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("paymentType", "OWN_TRANSFER", "duplicateFound", true));
        assertThat(r.matchedRuleIds()).containsExactly("DUP-OWN-ACCOUNT-EXEMPT");
        assertThat(r.output("outcome", String.class)).isEqualTo("PROCEED");
    }

    @Test
    void noEarlierPaymentProceeds(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("paymentType", "SG_FAST_ACCOUNT", "duplicateFound", false));
        assertThat(r.matchedRuleIds()).containsExactly("DUP-NOT-FOUND");
        assertThat(r.output("outcome", String.class)).isEqualTo("PROCEED");
    }
}
