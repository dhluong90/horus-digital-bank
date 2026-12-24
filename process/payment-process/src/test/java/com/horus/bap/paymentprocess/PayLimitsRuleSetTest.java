package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.List;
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
                "LIM-UNKNOWN-TYPE",
                "LIM-UNKNOWN-CHANNEL",
                "LIM-OWN-TRANSFER",
                "LIM-P2P-MINOR",
                "LIM-P2P-BASIC",
                "LIM-P2P-UNKNOWN-SEGMENT",
                "LIM-P2P-PRESTIGE-PWA",
                "LIM-P2P-RETAIL-PWA",
                "LIM-P2P-API", "LIM-P2P-OTHER-CHANNEL",
                "LIM-FAMILY-ALLOWANCE",
                "LIM-FAST-PRESTIGE",
                "LIM-FAST-API",
                "LIM-FAST-RETAIL",
                "LIM-BILL-PWA",
                "LIM-BILL-API", "LIM-BILL-OTHER-CHANNEL",
                "LIM-XB-PAYNOW",
                "LIM-SWIFT-OUT",
                "LIM-INT-THIRD-PARTY",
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

    /** #641: the app and the profile send SG_BILL; older callers say BILL_PAYMENT. Both are bills and share one limit. */
    private static final String[] BILL_NAMES = {"BILL_PAYMENT", "SG_BILL"};

    @Test
    void billPaymentPwaLimit(RuleSetUnderTest rules) {
        for (String type : BILL_NAMES) {
            DecisionResult r = rules.evaluate(inputs(type, "PWA", "RETAIL", 8_540));
            assertThat(r.matchedRuleIds()).containsExactly("LIM-BILL-PWA");
            assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 1_000_000));
            assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 1_000_000));
            assertThat(r.output("limitType", String.class)).isEqualTo("BILL_PAYMENT");
        }
    }

    @Test
    void billPaymentApiLimit(RuleSetUnderTest rules) {
        for (String type : BILL_NAMES) {
            DecisionResult r = rules.evaluate(inputs(type, "API", "RETAIL", 100_000));
            assertThat(r.matchedRuleIds()).containsExactly("LIM-BILL-API");
            assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 5_000_000));
            assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 2_500_000));
            assertThat(r.output("limitType", String.class)).isEqualTo("BILL_PAYMENT");
        }
    }

    @Test
    void internalTransferOverDailyLimitDeclinesAndPreservesSlice0InputContract(RuleSetUnderTest rules) {
        DecisionResult slice0Decline = rules.evaluate(inputs("INTERNAL_TRANSFER", "PWA", null, 350_000));
        assertThat(slice0Decline.matchedRuleIds()).containsExactly("LIM-INT-DAILY");
        assertThat(slice0Decline.output("outcome", String.class)).isEqualTo("DECLINE");
        assertThat(slice0Decline.output("reasonCode", String.class)).isEqualTo("LIMIT_EXCEEDED");
        assertThat(slice0Decline.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
        assertThat(slice0Decline.output("limitType", String.class)).isEqualTo("INTERNAL_TRANSFER");
    }

    /** #641: a cap set on transfers to another customer must not land on own transfers. Same figures as before, its own counter. */
    @Test
    void aTransferToAnotherCustomerHasItsOwnCounter(RuleSetUnderTest rules) {
        for (long projected : new long[] {20_000, 350_000}) {
            DecisionResult r = rules.evaluate(inputs("SG_INTERNAL_THIRD_PARTY", "PWA", "RETAIL", projected));
            assertThat(r.matchedRuleIds()).containsExactly("LIM-INT-THIRD-PARTY");
            assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
            assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
            assertThat(r.output("limitType", String.class)).isEqualTo("SG_INTERNAL_THIRD_PARTY");
        }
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
    void defaultRowCatchesADeclaredTypeAndChannelNoRowNames(RuleSetUnderTest rules) {
        DecisionResult allow = rules.evaluate(inputs("SG_INTERNAL_OWN", "BRANCH", "RETAIL", 20_000));
        assertThat(allow.matchedRuleIds()).containsExactly("LIM-DEFAULT");
        assertThat(allow.output("outcome", String.class)).isEqualTo("ALLOW");
        assertThat(allow.output("reasonCode", String.class)).isEqualTo("OK");
        assertThat(allow.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 300_000));
    }

    /** #309 (security review): a missing, null or blank payment type or channel is declined, never given the 3000 SGD default. */
    @Test
    void aMissingNullOrBlankPaymentTypeOrChannelIsDeclined(RuleSetUnderTest rules) {
        for (String type : new String[] {null, "", "  "}) {
            DecisionResult r = rules.evaluate(inputs(type, "PWA", "RETAIL", 5_000));
            assertThat(r.matchedRuleIds()).as("paymentType=" + type).containsExactly("LIM-UNKNOWN-TYPE");
            assertThat(r.output("outcome", String.class)).isEqualTo("DECLINE");
            assertThat(r.output("reasonCode", String.class)).isEqualTo("PAYMENT_TYPE_NOT_SUPPORTED");
        }
        for (String channel : new String[] {null, "", "  "}) {
            DecisionResult r = rules.evaluate(inputs("SG_P2P", channel, "RETAIL", 5_000));
            assertThat(r.matchedRuleIds()).as("channel=" + channel).containsExactly("LIM-UNKNOWN-CHANNEL");
            assertThat(r.output("outcome", String.class)).isEqualTo("DECLINE");
            assertThat(r.output("reasonCode", String.class)).isEqualTo("CHANNEL_NOT_SUPPORTED");
        }
        // Both keys absent, as the old Slice 0 callers sent it: declined too.
        DecisionResult none = rules.evaluate(Map.of("projectedDailyTotal", Money.ofMinor("SGD", 20_000)));
        assertThat(none.matchedRuleIds()).containsExactly("LIM-UNKNOWN-TYPE");
        assertThat(none.output("outcome", String.class)).isEqualTo("DECLINE");
    }

    /**
     * A null or absent segment gets the lowest tier of the payment type, as an unknown one does: the engine finds a null target in no
     * list, so {@code segment not in [...]} is true for null.
     */
    @Test
    void aNullSegmentGetsTheLowestTier(RuleSetUnderTest rules) {
        var absent = inputs("SG_P2P", "PWA", null, 5_000);
        absent.remove("segment");
        for (Map<String, Object> in : List.of(inputs("SG_P2P", "PWA", null, 5_000), absent)) {
            DecisionResult r = rules.evaluate(in);
            assertThat(r.matchedRuleIds()).as("segment key present=" + in.containsKey("segment")).containsExactly("LIM-P2P-UNKNOWN-SEGMENT");
            assertThat(r.output("outcome", String.class)).isEqualTo("ALLOW");
            assertThat(r.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000));
            assertThat(r.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 10_000));
        }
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

    /**
     * #309 (security review M3): the customer record gave no segment, or one the limits do not know. The payment gets the lowest tier of
     * its type, never retail. For PayNow that is MINOR (S$200 a day, S$100 each), tighter than BASIC_ONLY (S$500, S$200).
     */
    @Test
    void anEmptyOrUnknownSegmentGetsTheLowestTier(RuleSetUnderTest rules) {
        for (String segment : new String[] {"", "VIP_GOLD"}) {
            DecisionResult p2p = rules.evaluate(inputs("SG_P2P", "PWA", segment, 5_000));
            assertThat(p2p.matchedRuleIds()).containsExactly("LIM-P2P-UNKNOWN-SEGMENT");
            assertThat(p2p.output("dailyLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 20_000));
            assertThat(p2p.output("perTxnLimit", Money.class)).isEqualTo(Money.ofMinor("SGD", 10_000));
        }
        // FAST has no tier below the retail row, so the retail row is already the lowest.
        assertThat(rules.evaluate(inputs("SG_FAST", "PWA", "", 5_000)).matchedRuleIds()).containsExactly("LIM-FAST-RETAIL");
        // A known segment is untouched.
        assertThat(rules.evaluate(inputs("SG_P2P", "PWA", "NON_RESIDENT", 5_000)).matchedRuleIds()).containsExactly("LIM-P2P-RETAIL-PWA");
    }

    /** Security review: a payment type or channel outside the declared set is declined with its own reason, not given the default limit. */
    @Test
    void aPaymentTypeOrChannelOutsideTheDeclaredSetIsDeclined(RuleSetUnderTest rules) {
        DecisionResult type = rules.evaluate(inputs("CRYPTO_TRANSFER", "PWA", "RETAIL", 5_000));
        assertThat(type.matchedRuleIds()).containsExactly("LIM-UNKNOWN-TYPE");
        assertThat(type.output("outcome", String.class)).isEqualTo("DECLINE");
        assertThat(type.output("reasonCode", String.class)).isEqualTo("PAYMENT_TYPE_NOT_SUPPORTED");

        DecisionResult channel = rules.evaluate(inputs("SG_P2P", "ATM", "RETAIL", 5_000));
        assertThat(channel.matchedRuleIds()).containsExactly("LIM-UNKNOWN-CHANNEL");
        assertThat(channel.output("outcome", String.class)).isEqualTo("DECLINE");
        assertThat(channel.output("reasonCode", String.class)).isEqualTo("CHANNEL_NOT_SUPPORTED");
        // BRANCH is declared and still reaches a limit row.
        assertThat(rules.evaluate(inputs("SG_P2P", "BRANCH", "RETAIL", 5_000)).output("outcome", String.class)).isEqualTo("ALLOW");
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

    /** #641: at the branch a bill and a PayNow payment keep the default S$3,000 and count by themselves, not with own transfers. */
    @Test
    void aBillOrAPayNowPaymentAtTheBranchCountsUnderItsOwnLimit(RuleSetUnderTest rules) {
        for (String[] c : new String[][] {{"SG_BILL", "BILL_PAYMENT"}, {"BILL_PAYMENT", "BILL_PAYMENT"}, {"SG_P2P", "SG_P2P"}}) {
            DecisionResult r = rules.evaluate(inputs(c[0], "BRANCH", "RETAIL", 20_000));
            assertThat(r.output("outcome", String.class)).as(c[0]).isEqualTo("ALLOW");
            assertThat(r.output("limitType", String.class)).as(c[0]).isEqualTo(c[1]);
            assertThat(r.output("dailyLimit", Money.class)).as(c[0]).isEqualTo(Money.ofMinor("SGD", 300_000));
            assertThat(r.output("perTxnLimit", Money.class)).as(c[0]).isEqualTo(Money.ofMinor("SGD", 300_000));
        }
    }
}
