package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-cooling-off.yaml")
class PayCoolingOffRuleSetTest {

    private static Map<String, Object> inputs(
            String paymentType, int deviceAgeHours, int payeeAgeHours, long amountMinor) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("deviceAgeHours", deviceAgeHours);
        map.put("payeeAgeHours", payeeAgeHours);
        map.put("amount", Money.ofMinor("SGD", amountMinor));
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "CO-OWN-TRANSFER-ALLOW",
                "CO-NEW-DEVICE-HIGH-RISK-BLOCK",
                "CO-NEW-DEVICE-COOLING-STEP-UP",
                "CO-NEW-PAYEE-CAP-EXCEEDED",
                "CO-NEW-PAYEE-STEP-UP",
                "CO-DEFAULT-ALLOW");
    }

    @Test
    void ownTransferBypassesCoolingOffEvenOnNewDevice(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("OWN_TRANSFER", 1, 1, 500_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-OWN-TRANSFER-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NONE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
    }

    @Test
    void newDeviceBlocksInstantThirdPartyOverCoolingOffCap(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 6, 48, 150_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-DEVICE-HIGH-RISK-BLOCK");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_DEVICE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 100_000));
    }

    @Test
    void newDeviceRequiresStepUpWithinCoolingOffCap(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 11, 48, 100_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-DEVICE-COOLING-STEP-UP");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("COOLING_OFF_STEP_UP");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_DEVICE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 100_000));
    }

    @Test
    void newPayeeExceeding24hCapIsBlocked(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 72, 12, 600_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-CAP-EXCEEDED");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("NEW_PAYEE_CAP_EXCEEDED");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_PAYEE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
    }

    @Test
    void newPayeeWithin24hCapRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 72, 23, 250_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-STEP-UP");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NEW_PAYEE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
    }

    @Test
    void establishedDeviceAndPayeeAllowsPayment(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 48, 72, 200_000));
        assertThat(r.matchedRuleIds()).containsExactly("CO-DEFAULT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(r.output("stepUpHint", String.class)).isEqualTo("NONE");
        assertThat(r.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) gets the same cooling-off rules and caps as SG_FAST. */
    @Test
    void anOtherBankAccountPaymentGetsTheSameCoolingOff(RuleSetUnderTest rules) {
        DecisionResult device = rules.evaluate(inputs("SG_FAST_ACCOUNT", 11, 48, 100_000));
        assertThat(device.matchedRuleIds()).containsExactly("CO-NEW-DEVICE-COOLING-STEP-UP");
        assertThat(device.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 100_000));

        DecisionResult payee = rules.evaluate(inputs("SG_FAST_ACCOUNT", 72, 12, 600_000));
        assertThat(payee.matchedRuleIds()).containsExactly("CO-NEW-PAYEE-CAP-EXCEEDED");
        assertThat(payee.output("coolingOffCap", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));

        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 11, 48, 200_000)).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 11, 48, 200_000)).matchedRuleIds());
        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 72, 12, 100_000)).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 72, 12, 100_000)).matchedRuleIds());
    }
}
