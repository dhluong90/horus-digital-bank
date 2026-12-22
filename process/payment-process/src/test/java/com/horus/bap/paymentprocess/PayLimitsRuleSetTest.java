package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-limits.yaml")
class PayLimitsRuleSetTest {

    private static Map<String, Object> inputs(
            String paymentType, String channel, String segment, long projectedDailyMinor) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("channel", channel);
        map.put("segment", segment);
        map.put("projectedDailyTotal", Money.ofMinor("SGD", projectedDailyMinor));
        // the configured daily totals of the two overseas types (payment-process.limits.overseas): the bank's defaults
        map.put("xbPaynowDailyLimit", Money.ofMinor("SGD", 100_000));
        map.put("swiftOutDailyLimit", Money.ofMinor("SGD", 5_000_000));
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "LIM-OWN-TRANSFER",
                "LIM-P2P-MINOR",
                "LIM-P2P-BASIC",
                "LIM-P2P-PRESTIGE-PWA",
                "LIM-P2P-RETAIL-PWA",
                "LIM-P2P-API",
                "LIM-FAMILY-ALLOWANCE",
                "LIM-FAST-PRESTIGE",
                "LIM-FAST-API",
                "LIM-FAST-RETAIL",
                "LIM-BILL-PWA",
                "LIM-BILL-API",
                "LIM-XB-PAYNOW",
                "LIM-SWIFT-OUT",
                "LIM-INT-DAILY",
                "LIM-INT-ALLOW",
                "LIM-DEFAULT");
    }

    @Test
    void ownTransferLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("OWN_TRANSFER", "PWA", "RETAIL", 10_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-OWN-TRANSFER");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("OWN_TRANSFER");
    }

    @Test
    void p2pMinorLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", "PWA", "MINOR", 5_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-P2P-MINOR");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 10_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_P2P");
    }

    @Test
    void p2pBasicLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", "PWA", "BASIC_ONLY", 10_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-P2P-BASIC");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 50_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_P2P");
    }

    @Test
    void p2pPrestigePwaLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", "PWA", "PRESTIGE", 100_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-P2P-PRESTIGE-PWA");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 1_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_P2P");
    }

    @Test
    void p2pRetailPwaLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", "PWA", "RETAIL", 50_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-P2P-RETAIL-PWA");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 80_000));
        assertThat(r.output("reasonMessage", String.class)).isEqualTo("Within the retail PayNow limit of S$800 a payment.");
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_P2P");
    }

    /** #340: Satish's family allowance to his mother in Johor Bahru sits in its own row and its own counter, added by configuration only. */
    @Test
    void familyAllowanceHasItsOwnLimitAndWording(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAMILY_ALLOWANCE", "PWA", "RETAIL", 30_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-FAMILY-ALLOWANCE");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 200_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 50_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_FAMILY_ALLOWANCE");
        assertThat(r.output("reasonMessage", String.class)).isEqualTo("Within the family allowance limit of S$500 a payment.");
    }

    @Test
    void p2pApiLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", "API", "RETAIL", 50_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-P2P-API");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 500_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_P2P");
    }

    @Test
    void fastPrestigeLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", "PWA", "PRESTIGE", 500_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-FAST-PRESTIGE");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_FAST");
    }

    @Test
    void fastApiLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", "API", "RETAIL", 500_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-FAST-API");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_FAST");
    }

    @Test
    void fastRetailPwaLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", "PWA", "RETAIL", 500_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-FAST-RETAIL");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_000_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("SG_FAST");
    }

    @Test
    void billPaymentPwaLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("BILL_PAYMENT", "PWA", "RETAIL", 8_540));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-BILL-PWA");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 1_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 1_000_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("BILL_PAYMENT");
    }

    @Test
    void billPaymentApiLimit(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("BILL_PAYMENT", "API", "RETAIL", 100_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-BILL-API");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
        assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_500_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("BILL_PAYMENT");
    }

    @Test
    void internalTransferOverDailyLimitDeclinesAndPreservesSlice0InputContract(RuleSetUnderTest rules) {
        DecisionResult slice0Decline = rules.evaluate(Map.of("projectedDailyTotal", Money.ofMinor("SGD", 350_000)));
        assertThat(slice0Decline.matchedRuleIds()).containsExactly("LIM-INT-DAILY");
        assertThat(slice0Decline.output("outcome", String.class)).isEqualTo("DECLINE");
        assertThat(slice0Decline.output("reasonCode", String.class)).isEqualTo("LIMIT_EXCEEDED");
        assertThat(slice0Decline.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
        assertThat(slice0Decline.output("limitType", String.class)).isEqualTo("INTERNAL_TRANSFER");
    }

    @Test
    void internalTransferWithinLimitAllows(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("INTERNAL_TRANSFER", "PWA", "PRESTIGE", 20_000));
        assertThat(r.matchedRuleIds()).containsExactly("LIM-INT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
        assertThat(r.output("limitType", String.class)).isEqualTo("INTERNAL_TRANSFER");
    }

    @Test
    void defaultRowPreservesSlice0AllowWhenOnlyProjectedDailyTotalProvided(RuleSetUnderTest rules) {
        DecisionResult slice0Allow = rules.evaluate(Map.of("projectedDailyTotal", Money.ofMinor("SGD", 20_000)));
        assertThat(slice0Allow.matchedRuleIds()).containsExactly("LIM-DEFAULT");
        assertThat(slice0Allow.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(slice0Allow.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(slice0Allow.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
    }

    /** #379: a payment to another bank's account (profile type SG_FAST_ACCOUNT) gets exactly the FAST limits of SG_FAST. */
    @Test
    void anOtherBankAccountPaymentGetsTheSameFastLimits(RuleSetUnderTest rules) {
        DecisionResult retail = rules.evaluate(inputs("SG_FAST_ACCOUNT", "PWA", "RETAIL", 500_000));
        assertThat(retail.matchedRuleIds()).containsExactly("LIM-FAST-RETAIL");
        assertThat(retail.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
        assertThat(retail.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_000_000));
        assertThat(retail.output("limitType", String.class)).isEqualTo("SG_FAST");

        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", "PWA", "PRESTIGE", 500_000)).matchedRuleIds())
                .containsExactly("LIM-FAST-PRESTIGE");
        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", "API", "RETAIL", 500_000)).matchedRuleIds())
                .containsExactly("LIM-FAST-API");
        for (String channel : new String[] {"PWA", "API"}) {
            for (String segment : new String[] {"RETAIL", "PRESTIGE", "MINOR", "BASIC_ONLY"}) {
                DecisionResult fast = rules.evaluate(inputs("SG_FAST", channel, segment, 500_000));
                DecisionResult account = rules.evaluate(inputs("SG_FAST_ACCOUNT", channel, segment, 500_000));
                assertThat(account.matchedRuleIds()).isEqualTo(fast.matchedRuleIds());
                assertThat(account.output("dailyLimit", Money.class)).isEqualTo(fast.output("dailyLimit", Money.class));
                assertThat(account.output("perTxnLimit", Money.class)).isEqualTo(fast.output("perTxnLimit", Money.class));
            }
        }
    }

    /** #309: the customer record gave no segment; the limit falls to the retail row, never to a higher one. */
    @Test
    void anEmptySegmentFallsToTheRetailRow(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs("SG_P2P", "PWA", "", 5_000)).matchedRuleIds()).containsExactly("LIM-P2P-RETAIL-PWA");
        assertThat(rules.evaluate(inputs("SG_FAST", "PWA", "", 5_000)).matchedRuleIds()).containsExactly("LIM-FAST-RETAIL");
    }

    /** M6: Satish sends USD 1,000 by SWIFT (about SGD 1,341) and SGD 300 to a number in India; each type has its own counter. */
    @Test
    void overseasPaymentsHaveTheirOwnLimits(RuleSetUnderTest rules) {
        DecisionResult swift = rules.evaluate(inputs("SG_SWIFT_OUT", "PWA", "RETAIL", 134_100));
        assertThat(swift.matchedRuleIds()).containsExactly("LIM-SWIFT-OUT");
        assertThat(swift.output("limitType", String.class)).isEqualTo("SG_SWIFT_OUT");
        assertThat(swift.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
        DecisionResult paynow = rules.evaluate(inputs("SG_XB_PAYNOW", "PWA", "RETAIL", 30_000));
        assertThat(paynow.matchedRuleIds()).containsExactly("LIM-XB-PAYNOW");
        assertThat(paynow.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 100_000));
        assertThat(paynow.output("limitType", String.class)).isEqualTo("SG_XB_PAYNOW");
    }

    /** M6: a tenant that sets its own totals changes what the rule applies; the rule set holds no figure of its own. */
    @Test
    void theOverseasLimitsFollowTheConfiguredTotals(RuleSetUnderTest rules) {
        Map<String, Object> in = inputs("SG_XB_PAYNOW", "PWA", "RETAIL", 30_000);
        in.put("xbPaynowDailyLimit", Money.ofMinor("SGD", 250_000));
        assertThat(rules.evaluate(in).output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 250_000));
        Map<String, Object> swift = inputs("SG_SWIFT_OUT", "PWA", "RETAIL", 30_000);
        swift.put("swiftOutDailyLimit", Money.ofMinor("SGD", 2_000_000));
        assertThat(rules.evaluate(swift).output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_000_000));
    }
}
