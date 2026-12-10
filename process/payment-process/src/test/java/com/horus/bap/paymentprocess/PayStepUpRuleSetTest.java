package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-step-up.yaml")
class PayStepUpRuleSetTest {

    private static Map<String, Object> inputs(
            String paymentType, long amountMinor, boolean payeeNew, int payeeAgeHours, String scamHint) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("amount", Money.ofMinor("SGD", amountMinor));
        map.put("payeeNew", payeeNew);
        map.put("payeeAgeHours", payeeAgeHours);
        map.put("scamHint", scamHint);
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "SU-OWN-TRANSFER-SKIP",
                "SU-SCAM-HINT",
                "SU-NEW-PAYEE-FLAG",
                "SU-NEW-PAYEE-AGE",
                "SU-P2P-FAST-THRESHOLD",
                "SU-BILL-THRESHOLD",
                "SU-INTERNAL-HIGH-AMOUNT",
                "SU-DEFAULT-NOT-REQUIRED");
    }

    @Test
    void ownTransferDoesNotRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("OWN_TRANSFER", 500_000, true, 1, "NEW_PAYEE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-OWN-TRANSFER-SKIP");
        assertThat(r.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("NONE");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    @Test
    void scamHintTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 20_000, false, 120, "HIGH_AMOUNT_NEW_PAYEE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-SCAM-HINT");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_HINT");
    }

    @Test
    void newPayeeFlagTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 10_000, true, 72, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-FLAG");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("NEW_PAYEE");
    }

    @Test
    void recentlyAddedPayeeUnder24HoursTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 10_000, false, 12, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-AGE");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("NEW_PAYEE");
    }

    @Test
    void p2pAndFastAtOrAboveThresholdRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 100_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-P2P-FAST-THRESHOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("AMOUNT_THRESHOLD");
    }

    @Test
    void billPaymentAtOrAboveThresholdRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("BILL_PAYMENT", 150_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-BILL-THRESHOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("AMOUNT_THRESHOLD");
    }

    @Test
    void highAmountInternalTransferRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("INTERNAL_TRANSFER", 500_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-INTERNAL-HIGH-AMOUNT");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("AMOUNT_THRESHOLD");
    }

    @Test
    void lowValueEstablishedPayeeDoesNotRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 50_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-DEFAULT-NOT-REQUIRED");
        assertThat(r.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("NONE");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) asks for step-up exactly as SG_FAST does. */
    @Test
    void anOtherBankAccountPaymentHitsTheSameStepUpRules(RuleSetUnderTest rules) {
        DecisionResult newPayee = rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, true, 0, "NONE"));
        assertThat(newPayee.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-FLAG");
        assertThat(newPayee.output("reasonCode", String.class)).isEqualTo("NEW_PAYEE");

        DecisionResult recent = rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, false, 12, "NONE"));
        assertThat(recent.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-AGE");
        assertThat(recent.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");

        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 100_000, false, 240, "NONE")).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 100_000, false, 240, "NONE")).matchedRuleIds());
    }
}
