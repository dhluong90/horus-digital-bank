package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-account-validation.yaml")
class PayAccountValidationRuleSetTest {

    private static Map<String, Object> with(String key, Object value) {
        var inputs = new LinkedHashMap<String, Object>(Map.of(
                "productCode", "SAVINGS",
                "mandateType", "SINGLE",
                "paymentType", "SG_P2P",
                "accountCurrency", "SGD"));
        inputs.put(key, value);
        return inputs;
    }

    @Test
    void rejectsIneligibleProduct(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("productCode", "FIXED_DEPOSIT"));
        assertThat(r.matchedRuleIds()).containsExactly("AV-PRODUCT-INELIGIBLE");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECTED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("ACCOUNT_NOT_ELIGIBLE");
    }

    @Test
    void rejectsInsufficientMandate(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("mandateType", "JOINT_ALL"));
        assertThat(r.matchedRuleIds()).containsExactly("AV-MANDATE-INSUFFICIENT");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECTED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("MANDATE_INSUFFICIENT");
    }

    @Test
    void rejectsNonSgdAccountForSchemePayments(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("accountCurrency", "USD"));
        assertThat(r.matchedRuleIds()).containsExactly("AV-CURRENCY-UNSUPPORTED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECTED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CURRENCY_MISMATCH");
    }

    @Test
    void acceptsValidProductMandateAndCurrency(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("mandateType", "JOINT_EITHER"));
        assertThat(r.matchedRuleIds()).containsExactly("AV-DEFAULT-VALID");
        assertThat(r.output("outcome", String.class)).isEqualTo("VALID");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) needs an SGD account, as SG_FAST does. */
    @Test
    void anOtherBankAccountPaymentNeedsAnSgdAccount(RuleSetUnderTest rules) {
        var inputs = with("accountCurrency", "USD");
        inputs.put("paymentType", "SG_FAST_ACCOUNT");
        DecisionResult r = rules.evaluate(inputs);
        assertThat(r.matchedRuleIds()).containsExactly("AV-CURRENCY-UNSUPPORTED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CURRENCY_MISMATCH");
    }

    /** #340, An: a family allowance from a USD account is refused like SG_P2P. */
    @Test
    void theFamilyAllowanceTypeNeedsAnSgdAccount(RuleSetUnderTest rules) {
        var inputs = with("accountCurrency", "USD");
        inputs.put("paymentType", "SG_FAMILY_ALLOWANCE");
        assertThat(rules.evaluate(inputs).matchedRuleIds()).containsExactly("AV-CURRENCY-UNSUPPORTED");
    }

    /** #641: a bill from a USD account is refused under both names of a bill. */
    @Test
    void aBillNeedsAnSgdAccountUnderEitherName(RuleSetUnderTest rules) {
        for (String bill : new String[] {"BILL_PAYMENT", "SG_BILL"}) {
            var inputs = with("accountCurrency", "USD");
            inputs.put("paymentType", bill);
            assertThat(rules.evaluate(inputs).matchedRuleIds()).as(bill).containsExactly("AV-CURRENCY-UNSUPPORTED");
        }
    }
}
