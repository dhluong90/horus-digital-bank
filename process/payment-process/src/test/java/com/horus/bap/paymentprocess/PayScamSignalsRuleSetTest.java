package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** pay-scam-signals (#304, D-103): points add up per signal; the verdict is pay-scam-outcome's. */
@RuleSetTest("rules/pay-scam-signals.yaml")
class PayScamSignalsRuleSetTest {

    private static Map<String, Object> inputs(boolean own, boolean newPayee, int deviceAgeHours, int velocity, int payeeRisk, boolean mule) {
        var map = new LinkedHashMap<String, Object>();
        map.put("ownAccount", own);
        map.put("newPayee", newPayee);
        map.put("deviceAgeHours", deviceAgeHours);
        map.put("velocityCount24h", velocity);
        map.put("payeeRiskScore", payeeRisk);
        map.put("muleListed", mule);
        return map;
    }

    private static int points(DecisionResult r) {
        return r.output("points", Number.class).intValue();
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly("SS-BASELINE", "SS-NEW-PAYEE", "SS-NEW-DEVICE", "SS-VELOCITY-ELEVATED",
                "SS-VELOCITY-BURST", "SS-PAYEE-RISK-ELEVATED", "SS-PAYEE-RISK-HIGH", "SS-MULE-LISTED");
    }

    /** Mei Ling pays a saved payee from her phone of two years: nothing adds. */
    @Test
    void anOrdinaryPaymentScoresNothing(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(false, false, 17_520, 1, 5, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-BASELINE");
        assertThat(points(r)).isZero();
    }

    /** Satish Kumar types a new account on a phone bound two days ago (48 hours): two signals, 60 points. */
    @Test
    void aNewPayeeOnANewDeviceAddsBoth(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(false, true, 48, 1, 5, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-BASELINE", "SS-NEW-PAYEE", "SS-NEW-DEVICE");
        assertThat(points(r)).isEqualTo(60);
        assertThat(r.outputs().get("signals")).isEqualTo(List.of("NONE", "NEW_PAYEE", "NEW_DEVICE"));
    }

    @Test
    void aDeviceBoundExactlySevenDaysAgoIsNoLongerNew(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs(false, false, 167, 0, 0, false)).matchedRuleIds()).contains("SS-NEW-DEVICE");
        assertThat(rules.evaluate(inputs(false, false, 168, 0, 0, false)).matchedRuleIds()).doesNotContain("SS-NEW-DEVICE");
    }

    @Test
    void velocityStepsUpAtFiveAndAgainAtTen(RuleSetUnderTest rules) {
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 4, 0, false)))).isZero();
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 5, 0, false)))).isEqualTo(20);
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 10, 0, false)))).isEqualTo(40);
    }

    @Test
    void payeeRiskStepsUpAtFiftyAndAgainAtEighty(RuleSetUnderTest rules) {
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 0, 49, false)))).isZero();
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 0, 60, false)))).isEqualTo(20);
        assertThat(points(rules.evaluate(inputs(false, false, 9_999, 0, 95, false)))).isEqualTo(40);
    }

    /** A payee on the mule list is 100 points on its own: past any hold cut-off a bank can set. */
    @Test
    void aMuleListedPayeeScoresAHundred(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(false, false, 9_999, 0, 0, true));
        assertThat(r.matchedRuleIds()).containsExactly("SS-BASELINE", "SS-MULE-LISTED");
        assertThat(points(r)).isEqualTo(100);
    }

    /** A transfer between a customer's own accounts is not a scam signal, whatever else is true. */
    @Test
    void anOwnAccountTransferScoresNothing(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs(true, true, 1, 12, 95, true));
        assertThat(r.matchedRuleIds()).containsExactly("SS-BASELINE");
        assertThat(points(r)).isZero();
        assertThat(r.outputs().get("signals")).isEqualTo(List.of("NONE"));
    }
}
