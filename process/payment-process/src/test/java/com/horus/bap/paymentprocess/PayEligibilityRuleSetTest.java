package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-eligibility.yaml")
class PayEligibilityRuleSetTest {

    private static Map<String, Object> baseInputs() {
        return Map.of(
                "partyStatus", "ACTIVE",
                "restricted", false,
                "kycState", "CURRENT",
                "paymentType", "SG_P2P",
                "channel", "PWA",
                "segment", "RETAIL");
    }

    private static Map<String, Object> with(String key, Object value) {
        var copy = new java.util.LinkedHashMap<>(baseInputs());
        copy.put(key, value);
        return copy;
    }

    @Test
    void e1InactivePartyIsRefusedWithoutDetailLeak(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("partyStatus", "SUSPENDED"));
        assertThat(r.matchedRuleIds()).containsExactly("E1-PARTY-INACTIVE");
        assertThat(r.output("outcome", String.class)).isEqualTo("REFUSED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CUSTOMER_NOT_ELIGIBLE");
    }

    @Test
    void e2RestrictedPartyReceivesGenericAccountRestricted(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("restricted", true));
        assertThat(r.matchedRuleIds()).containsExactly("E2-PARTY-RESTRICTED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REFUSED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("ACCOUNT_RESTRICTED");
    }

    @Test
    void e1ExpiredKycRefusesAllTypes(RuleSetUnderTest rules) {
        var inputs = new java.util.LinkedHashMap<>(baseInputs());
        inputs.put("kycState", "EXPIRED");
        inputs.put("paymentType", "OWN_TRANSFER");
        DecisionResult r = rules.evaluate(inputs);
        assertThat(r.matchedRuleIds()).containsExactly("E1-KYC-EXPIRED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REFUSED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("KYC_REVIEW_REQUIRED");
    }

    @Test
    void e1OverdueKycRefusesThirdPartyButAllowsOwnTransfer(RuleSetUnderTest rules) {
        DecisionResult thirdParty = rules.evaluate(with("kycState", "OVERDUE"));
        assertThat(thirdParty.matchedRuleIds()).containsExactly("E1-KYC-OVERDUE-THIRD-PARTY");
        assertThat(thirdParty.output("reasonCode", String.class)).isEqualTo("KYC_REVIEW_REQUIRED");

        var own = new java.util.LinkedHashMap<>(baseInputs());
        own.put("kycState", "OVERDUE");
        own.put("paymentType", "OWN_TRANSFER");
        DecisionResult ownAllowed = rules.evaluate(own);
        assertThat(ownAllowed.matchedRuleIds()).containsExactly("E-DEFAULT-ALLOW");
        assertThat(ownAllowed.output("outcome", String.class)).isEqualTo("ELIGIBLE");
    }

    @Test
    void e3TypeAndChannelEntitlementsAreChecked(RuleSetUnderTest rules) {
        DecisionResult typeDenied = rules.evaluate(with("segment", "BASIC_ONLY"));
        assertThat(typeDenied.matchedRuleIds()).containsExactly("E3-TYPE-NOT-ENTITLED");
        assertThat(typeDenied.output("reasonCode", String.class)).isEqualTo("PAYMENT_TYPE_NOT_ENTITLED");

        DecisionResult channelDenied = rules.evaluate(with("channel", "UNENROLLED"));
        assertThat(channelDenied.matchedRuleIds()).containsExactly("E3-CHANNEL-NOT-ENTITLED");
        assertThat(channelDenied.output("reasonCode", String.class)).isEqualTo("CHANNEL_NOT_ENTITLED");
    }

    @Test
    void e4MinorSegmentRefusesExternalTransfer(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(with("segment", "MINOR"));
        assertThat(r.matchedRuleIds()).containsExactly("E4-SEGMENT-MINOR-THIRD-PARTY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SEGMENT_NOT_ELIGIBLE");
    }

    @Test
    void defaultActiveEligibleCustomerPasses(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(baseInputs());
        assertThat(r.matchedRuleIds()).containsExactly("E-DEFAULT-ALLOW");
        assertThat(r.output("outcome", String.class)).isEqualTo("ELIGIBLE");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) has the same eligibility rules as SG_FAST. */
    @Test
    void anOtherBankAccountPaymentHasTheSameEligibility(RuleSetUnderTest rules) {
        for (String[] kv : new String[][] {{"kycState", "OVERDUE"}, {"segment", "BASIC_ONLY"}, {"segment", "MINOR"}}) {
            var fast = with(kv[0], kv[1]);
            fast.put("paymentType", "SG_FAST");
            var account = with(kv[0], kv[1]);
            account.put("paymentType", "SG_FAST_ACCOUNT");
            DecisionResult r = rules.evaluate(account);
            assertThat(r.output("outcome", String.class)).isEqualTo("REFUSED");
            assertThat(r.matchedRuleIds()).isEqualTo(rules.evaluate(fast).matchedRuleIds());
        }
    }

    /** #340, An: a family allowance sent by a customer the bank refuses SG_P2P is refused for the same reason, never ELIGIBLE. */
    @Test
    void E_340_theFamilyAllowanceTypeMeetsTheSameKycEntitlementAndJuniorControlsAsP2p(RuleSetUnderTest rules) {
        String[][] cases = {{"kycState", "OVERDUE", "E1-KYC-OVERDUE-THIRD-PARTY"},
                {"segment", "BASIC_ONLY", "E3-TYPE-NOT-ENTITLED"}, {"segment", "MINOR", "E4-SEGMENT-MINOR-THIRD-PARTY"}};
        for (String[] c : cases) {
            var p2p = new java.util.LinkedHashMap<>(with(c[0], c[1]));
            var family = new java.util.LinkedHashMap<>(p2p);
            family.put("paymentType", "SG_FAMILY_ALLOWANCE");
            assertThat(rules.evaluate(family).matchedRuleIds()).containsExactly(c[2]);
            assertThat(rules.evaluate(family).output("outcome", String.class)).isEqualTo("REFUSED");
            assertThat(rules.evaluate(p2p).matchedRuleIds()).isEqualTo(rules.evaluate(family).matchedRuleIds());
        }
    }
}
