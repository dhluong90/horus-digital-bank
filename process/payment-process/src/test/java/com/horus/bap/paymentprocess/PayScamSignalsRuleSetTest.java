package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-scam-signals.yaml")
class PayScamSignalsRuleSetTest {

    private static Map<String, Object> inputs(
            String paymentType,
            long amountMinor,
            int payeeAgeHours,
            int balanceDrainPct,
            int velocityCount24h,
            int hourOfDay,
            boolean muleFlag) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("amount", Money.ofMinor("SGD", amountMinor));
        map.put("payeeAgeHours", payeeAgeHours);
        map.put("balanceDrainPct", balanceDrainPct);
        map.put("velocityCount24h", velocityCount24h);
        map.put("hourOfDay", hourOfDay);
        map.put("muleFlag", muleFlag);
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "SS-OWN-TRANSFER-ALLOW",
                "SS-MULE-BLOCK",
                "SS-RAPID-DRAIN-NEW-PAYEE-BLOCK",
                "SS-VELOCITY-BURST-HOLD",
                "SS-RAPID-DRAIN-HOLD",
                "SS-OFF-HOURS-NEW-PAYEE-STEP-UP",
                "SS-HIGH-AMOUNT-NEW-PAYEE-STEP-UP",
                "SS-DEFAULT-ALLOW");
    }

    @Test
    void ownTransferAlwaysAllowed(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("OWN_TRANSFER", 500_000, 1, 95, 12, 2, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-OWN-TRANSFER-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("scamHint", String.class)).isEqualTo("NONE");
    }

    @Test
    void mulePayeeIsBlocked(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 50_000, 72, 10, 1, 14, true));
        assertThat(r.matchedRuleIds()).containsExactly("SS-MULE-BLOCK");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_SIGNAL_BLOCKED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("MULE_SUSPECT");
    }

    @Test
    void rapidDrainHighAmountToNewPayeeIsBlocked(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 500_000, 6, 85, 2, 15, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-RAPID-DRAIN-NEW-PAYEE-BLOCK");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_SIGNAL_BLOCKED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("RAPID_DRAIN");
    }

    @Test
    void velocityBurstHoldsForCallback(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 20_000, 72, 20, 10, 16, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-VELOCITY-BURST-HOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("HOLD_FOR_CALLBACK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_CALLBACK_REQUIRED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("HIGH_VELOCITY");
    }

    @Test
    void rapidDrainToExistingPayeeHoldsForCallback(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 150_000, 120, 90, 2, 11, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-RAPID-DRAIN-HOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("HOLD_FOR_CALLBACK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_CALLBACK_REQUIRED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("RAPID_DRAIN");
    }

    @Test
    void offHoursTransferToNewPayeeRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 25_000, 4, 15, 1, 3, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-OFF-HOURS-NEW-PAYEE-STEP-UP");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_STEP_UP_REQUIRED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("OFF_HOURS_NEW_PAYEE");
    }

    @Test
    void highAmountToNewPayeeRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("BILL_PAYMENT", 120_000, 10, 30, 1, 14, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-HIGH-AMOUNT-NEW-PAYEE-STEP-UP");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCAM_STEP_UP_REQUIRED");
        assertThat(r.output("scamHint", String.class)).isEqualTo("HIGH_AMOUNT_NEW_PAYEE");
    }

    @Test
    void normalTransferPassesWithoutSignals(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 50_000, 72, 10, 2, 14, false));
        assertThat(r.matchedRuleIds()).containsExactly("SS-DEFAULT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(r.output("scamHint", String.class)).isEqualTo("NONE");
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) hits the same scam rules as SG_FAST. */
    @Test
    void anOtherBankAccountPaymentHitsTheSameScamRules(RuleSetUnderTest rules) {
        DecisionResult drain = rules.evaluate(inputs("SG_FAST_ACCOUNT", 500_000, 6, 85, 2, 15, false));
        assertThat(drain.matchedRuleIds()).containsExactly("SS-RAPID-DRAIN-NEW-PAYEE-BLOCK");
        assertThat(drain.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(drain.output("scamHint", String.class)).isEqualTo("RAPID_DRAIN");

        DecisionResult hold = rules.evaluate(inputs("SG_FAST_ACCOUNT", 150_000, 120, 90, 2, 11, false));
        assertThat(hold.matchedRuleIds()).containsExactly("SS-RAPID-DRAIN-HOLD");
        assertThat(hold.output("outcome", String.class)).isEqualTo("HOLD_FOR_CALLBACK");

        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, 120, 10, 12, 15, false)).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 10_000, 120, 10, 12, 15, false)).matchedRuleIds());
        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, 6, 10, 1, 3, false)).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 10_000, 6, 10, 1, 3, false)).matchedRuleIds());
        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 150_000, 6, 10, 1, 15, false)).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 150_000, 6, 10, 1, 15, false)).matchedRuleIds());
    }
}
