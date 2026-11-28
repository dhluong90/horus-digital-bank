package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-notification.yaml")
class PayNotificationRuleSetTest {

    @Test
    void ownTransferCompletionSendsNoExternalAlert(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "OWN_TRANSFER",
                "event", "COMPLETED",
                "aboveThreshold", true));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-OWN-TRANSFER-SKIP");
        assertThat(r.output("notify", Boolean.class)).isFalse();
        assertThat(r.output("channel", String.class)).isEqualTo("NONE");
    }

    @Test
    void completedPaymentBelowThresholdIsSkipped(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_P2P",
                "event", "COMPLETED",
                "aboveThreshold", false));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-BELOW-THRESHOLD-SKIP");
        assertThat(r.output("notify", Boolean.class)).isFalse();
    }

    @Test
    void completedThirdPartyPaymentSendsAlertWithReportGuidance(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_P2P",
                "event", "COMPLETED",
                "aboveThreshold", true));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-COMPLETED");
        assertThat(r.output("notify", Boolean.class)).isTrue();
        assertThat(r.output("channel", String.class)).isEqualTo("PUSH_AND_EMAIL");
        assertThat(r.output("template", String.class)).isEqualTo("PAYMENT_COMPLETED");
        assertThat(r.output("message", String.class)).contains("report it immediately");
    }

    @Test
    void inboundCreditedSendsPushAlert(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "INBOUND_CREDIT",
                "event", "INBOUND_CREDITED",
                "aboveThreshold", true));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-INBOUND-CREDITED");
        assertThat(r.output("notify", Boolean.class)).isTrue();
        assertThat(r.output("template", String.class)).isEqualTo("PAYMENT_RECEIVED");
    }

    @Test
    void returnedPaymentNotifiesCustomer(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_FAST",
                "event", "RETURNED",
                "aboveThreshold", true));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-RETURNED");
        assertThat(r.output("notify", Boolean.class)).isTrue();
        assertThat(r.output("template", String.class)).isEqualTo("PAYMENT_RETURNED");
    }

    @Test
    void failedOrRejectedPaymentNotifiesNoFundsDeducted(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_FAST",
                "event", "FAILED",
                "aboveThreshold", true));
        assertThat(r.matchedRuleIds()).containsExactly("NTF-FAILURE-DEFAULT");
        assertThat(r.output("notify", Boolean.class)).isTrue();
        assertThat(r.output("message", String.class)).contains("no funds were deducted");
    }
}
