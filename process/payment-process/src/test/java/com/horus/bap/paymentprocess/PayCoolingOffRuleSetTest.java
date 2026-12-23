package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** pay-cooling-off (#302, D-103, D-104): the period and the total are inputs from the bank profile, 12 hours and SGD 200.00 by default. */
@RuleSetTest("rules/pay-cooling-off.yaml")
class PayCoolingOffRuleSetTest {

    private static final int WINDOW_HOURS = 12;
    private static final long MAX_TOTAL_MINOR = 20_000;

    private static Map<String, Object> inputs(String paymentType, boolean own, int deviceAgeHours, boolean newPayee,
                                              int payeeAgeHours, long amountMinor, long totalDuringMinor, int windowHours,
                                              long maxTotalMinor) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("ownAccount", own);
        map.put("deviceAgeHours", deviceAgeHours);
        map.put("coolingOffHours", windowHours);
        map.put("newPayee", newPayee);
        map.put("payeeAgeHours", payeeAgeHours);
        map.put("amount", Money.ofMinor("SGD", amountMinor));
        map.put("totalDuring", Money.ofMinor("SGD", totalDuringMinor));
        map.put("maxTotal", Money.ofMinor("SGD", maxTotalMinor));
        return map;
    }

    /** A saved payee, an old payee, the default period and total. */
    private static Map<String, Object> pay(int deviceAgeHours, long amountMinor, long totalDuringMinor) {
        return inputs("SG_FAST_ACCOUNT", false, deviceAgeHours, false, 72, amountMinor, totalDuringMinor, WINDOW_HOURS, MAX_TOTAL_MINOR);
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "CO-OWN-ACCOUNT-ALLOW",
                "CO-NEW-DEVICE-NEW-PAYEE-BLOCK",
                "CO-NEW-DEVICE-TOTAL-BLOCK",
                "CO-NEW-PAYEE-CAP-EXCEEDED",
                "CO-NEW-PAYEE-STEP-UP",
                "CO-DEFAULT-ALLOW");
    }

    /** #302: Satish bound a new phone 2 hours ago; SGD 500.00 is over the SGD 200.00 total, so it is refused. */
    @Test
    void CO_302_insideTheWindowAndOverTheTotalIsRefused(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(pay(2, 50_000, 50_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-DEVICE-TOTAL-BLOCK");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_DEVICE");
    }

    /** Below the threshold: SGD 150.00 in total while the device is new goes through. */
    @Test
    void CO_302_insideTheWindowAndBelowTheTotalIsAllowed(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(pay(2, 15_000, 15_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
    }

    /** The total is a ceiling that counts earlier payments: SGD 150.00 then SGD 100.00 makes SGD 250.00. */
    @Test
    void CO_302_earlierPaymentsCountTowardsTheTotal(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(pay(5, 10_000, 25_000)).matchedRuleIds()).containsExactly("CO-NEW-DEVICE-TOTAL-BLOCK");
    }

    /** Exactly SGD 200.00 is not above the total. */
    @Test
    void CO_302_exactlyTheTotalIsAllowed(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(pay(5, 20_000, 20_000)).matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
    }

    /** Outside the window: 12 hours after binding, SGD 500.00 goes through. */
    @Test
    void CO_302_outsideTheWindowIsAllowed(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(pay(12, 50_000, 50_000)).matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
        assertThat(rules.evaluate(pay(11, 50_000, 50_000)).matchedRuleIds()).containsExactly("CO-NEW-DEVICE-TOTAL-BLOCK");
    }

    /** D-104: during the window a new payee cannot be paid at all, even SGD 10.00. */
    @Test
    void CO_302_aNewPayeeIsRefusedInsideTheWindowEvenForASmallAmount(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", false, 3, true, 100000, 1_000, 1_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-DEVICE-NEW-PAYEE-BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("COOLING_OFF_ACTIVE");
    }

    /** D-103: the bank sets the period and the total in the profile; a 24 hour period and SGD 1,000.00 total move the lines. */
    @Test
    void CO_302_thePeriodAndTheTotalAreProfileValues(RuleSetUnderTest rules) {
        var strict = inputs("SG_FAST_ACCOUNT", false, 18, false, 72, 50_000, 50_000, 24, 100_000);
        assertThat(rules.evaluate(strict).matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
        var overTotal = inputs("SG_FAST_ACCOUNT", false, 18, false, 72, 150_000, 150_000, 24, 100_000);
        assertThat(rules.evaluate(overTotal).matchedRuleIds()).containsExactly("CO-NEW-DEVICE-TOTAL-BLOCK");
        var afterWindow = inputs("SG_FAST_ACCOUNT", false, 25, false, 72, 150_000, 150_000, 24, 100_000);
        assertThat(rules.evaluate(afterWindow).matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
    }

    @Test
    void ownAccountPaymentsAreExemptEvenOnANewDevice(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("INTERNAL_TRANSFER", true, 1, true, 1, 500_000, 500_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(r.matchedRuleIds()).containsExactly("CO-OWN-ACCOUNT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NONE");
    }

    @Test
    void newPayeeExceeding24hCapIsBlocked(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", false, 72, false, 12, 600_000, 600_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-CAP-EXCEEDED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("NEW_PAYEE_CAP_EXCEEDED");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
    }

    @Test
    void newPayeeWithin24hCapRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", false, 72, false, 23, 250_000, 250_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-STEP-UP");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_PAYEE");
    }

    @Test
    void establishedDeviceAndPayeeAllowsPayment(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(pay(48, 200_000, 200_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    /** #340, An: a new payee over S$5,000 or inside 24 hours meets the same block and step-up for the family allowance as for SG_P2P. */
    @Test
    void CO_340_theFamilyAllowanceTypeMeetsTheNewPayeeCapAndStepUp(RuleSetUnderTest rules) {
        var cap = rules.evaluate(inputs("SG_FAMILY_ALLOWANCE", false, 72, false, 12, 600_000, 600_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(cap.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-CAP-EXCEEDED");
        var step = rules.evaluate(inputs("SG_FAMILY_ALLOWANCE", false, 72, false, 23, 250_000, 250_000, WINDOW_HOURS, MAX_TOTAL_MINOR));
        assertThat(step.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-STEP-UP");
    }
}
