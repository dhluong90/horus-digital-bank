package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** pay-scam-outcome (#304, D-103): the two cut-offs are inputs from the bank profile, 40 and 70 by default. */
@RuleSetTest("rules/pay-scam-outcome.yaml")
class PayScamOutcomeRuleSetTest {

    private static Map<String, Object> inputs(int points, int warn, int hold) {
        var map = new LinkedHashMap<String, Object>();
        map.put("points", points);
        map.put("warnScore", warn);
        map.put("holdScore", hold);
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly("SO-HOLD", "SO-WARN", "SO-ALLOW");
    }

    @Test
    void belowTheWarnCutOffIsAllowed(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(30, 40, 70));
        assertThat(r.matchedRuleIds()).containsExactly("SO-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("scamHint", String.class)).isEqualTo("NONE");
    }

    @Test
    void aWarnedPaymentAsksForStepUpThroughTheHint(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(40, 40, 70));
        assertThat(r.matchedRuleIds()).containsExactly("SO-WARN");
        assertThat(r.output("outcome", String.class)).isEqualTo("WARN");
        assertThat(r.output("scamHint", String.class)).isEqualTo("SCAM_WARN");
    }

    @Test
    void sixtyPointsOfNewPayeeAndNewDeviceIsOnlyAWarning(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs(60, 40, 70)).output("outcome", String.class)).isEqualTo("WARN");
    }

    @Test
    void seventyPointsHoldsForACallBack(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(70, 40, 70));
        assertThat(r.matchedRuleIds()).containsExactly("SO-HOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("HOLD");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_CALLBACK_REQUIRED");
    }

    /** A bank that sets a stricter cut-off in its profile holds what the default would only warn about. */
    @Test
    void theCutOffsComeFromTheProfile(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs(60, 30, 50)).output("outcome", String.class)).isEqualTo("HOLD");
        assertThat(rules.evaluate(inputs(60, 30, 90)).output("outcome", String.class)).isEqualTo("WARN");
    }
}
