package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-screening.yaml")
class PayScreeningRuleSetTest {

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "SCR-OWN-ACCOUNT-EXEMPT",
                "SCR-OWN-TRANSFER-SKIP",
                "SCR-TRUE-HIT",
                "SCR-POSSIBLE-HIT",
                "SCR-NOT-SCREENED",
                "SCR-NAME-UNAVAILABLE",
                "SCR-INSTANT-UNAVAILABLE-REJECT",
                "SCR-BATCH-UNAVAILABLE-WAIT",
                "SCR-CLEAR-INBOUND",
                "SCR-CLEAR-OUTBOUND",
                "SCR-DEFAULT-FAIL-CLOSED");
    }

    @Test
    void anOwnAccountCreditIsExemptAndNamesTheAuditReason(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "INTERNAL_TRANSFER",
                "direction", "OUTBOUND",
                "screeningStatus", "EXEMPT_OWN_ACCOUNT"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-OWN-ACCOUNT-EXEMPT");
        assertThat(r.output("outcome", String.class)).isEqualTo("SKIP");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("EXEMPT_OWN_ACCOUNT");
        assertThat(r.output("failClosed", Boolean.class)).isFalse();
    }

    @Test
    void ownTransferSkipsScreening(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "OWN_TRANSFER",
                "direction", "OUTBOUND",
                "screeningStatus", "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-OWN-TRANSFER-SKIP");
        assertThat(r.output("outcome", String.class)).isEqualTo("SKIP");
        assertThat(r.output("action", String.class)).isEqualTo("PROCEED");
        assertThat(r.output("failClosed", Boolean.class)).isFalse();
    }

    @Test
    void trueHitFreezesAndBlocks(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_FAST",
                "direction", "OUTBOUND",
                "screeningStatus", "TRUE_HIT"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-TRUE-HIT");
        assertThat(r.output("outcome", String.class)).isEqualTo("BLOCK");
        assertThat(r.output("action", String.class)).isEqualTo("FREEZE_AND_BLOCK");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SANCTIONS_HIT");
        assertThat(r.output("failClosed", Boolean.class)).isTrue();
    }

    @Test
    void possibleHitRoutesToFourEyesReview(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_P2P",
                "direction", "OUTBOUND",
                "screeningStatus", "POSSIBLE_HIT"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-POSSIBLE-HIT");
        assertThat(r.output("outcome", String.class)).isEqualTo("REVIEW");
        assertThat(r.output("action", String.class)).isEqualTo("COMPLIANCE_FOUR_EYES");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_REVIEW_REQUIRED");
        assertThat(r.output("failClosed", Boolean.class)).isTrue();
    }

    @Test
    void instantPaymentFailsClosedOnScreeningUnavailableOrError(RuleSetUnderTest rules) {
        DecisionResult unavailable = rules.evaluate(Map.of(
                "paymentType", "SG_P2P",
                "direction", "OUTBOUND",
                "screeningStatus", "UNAVAILABLE"));
        assertThat(unavailable.matchedRuleIds()).containsExactly("SCR-INSTANT-UNAVAILABLE-REJECT");
        assertThat(unavailable.output("outcome", String.class)).isEqualTo("REJECT");
        assertThat(unavailable.output("action", String.class)).isEqualTo("FAIL_CLOSED_REJECT");
        assertThat(unavailable.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(unavailable.output("failClosed", Boolean.class)).isTrue();

        DecisionResult error = rules.evaluate(Map.of(
                "paymentType", "SG_FAST",
                "direction", "OUTBOUND",
                "screeningStatus", "ERROR"));
        assertThat(error.matchedRuleIds()).containsExactly("SCR-INSTANT-UNAVAILABLE-REJECT");
        assertThat(error.output("outcome", String.class)).isEqualTo("REJECT");
        assertThat(error.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
    }

    @Test
    void batchPaymentQueuesForRetryWhenScreeningUnavailable(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "GIRO_BATCH",
                "direction", "OUTBOUND",
                "screeningStatus", "UNAVAILABLE"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-BATCH-UNAVAILABLE-WAIT");
        assertThat(r.output("outcome", String.class)).isEqualTo("WAIT");
        assertThat(r.output("action", String.class)).isEqualTo("QUEUE_RETRY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(r.output("failClosed", Boolean.class)).isFalse();
    }

    @Test
    void clearInboundProceeds(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "INBOUND_CREDIT",
                "direction", "INBOUND",
                "screeningStatus", "CLEAR"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-CLEAR-INBOUND");
        assertThat(r.output("outcome", String.class)).isEqualTo("CLEAR");
        assertThat(r.output("action", String.class)).isEqualTo("PROCEED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    @Test
    void clearOutboundProceeds(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_P2P",
                "direction", "OUTBOUND",
                "screeningStatus", "CLEAR"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-CLEAR-OUTBOUND");
        assertThat(r.output("outcome", String.class)).isEqualTo("CLEAR");
        assertThat(r.output("action", String.class)).isEqualTo("PROCEED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    @Test
    void unexpectedStatusFailsClosedByDefault(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of(
                "paymentType", "SG_FAST",
                "direction", "OUTBOUND",
                "screeningStatus", "UNKNOWN"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-DEFAULT-FAIL-CLOSED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECT");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(r.output("failClosed", Boolean.class)).isTrue();
    }

    /** M6: a payment with a party that was never screened is rejected, and no review can release it. */
    @Test
    void aPaymentWithAPartyThatWasNotScreenedIsRejected(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("paymentType", "SG_SWIFT_OUT", "direction", "OUTBOUND", "screeningStatus", "NOT_SCREENED"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-NOT-SCREENED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECT");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
        assertThat(r.output("failClosed", Boolean.class)).isTrue();
    }

    /** A proxy or QR payment whose lookup holds no registered name fails closed with a reason of its own, not the generic outage. */
    @Test
    void aProxyPaymentWithNoRegisteredNameIsRejectedWithItsOwnReason(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("paymentType", "SG_P2P", "direction", "OUTBOUND", "screeningStatus", "NAME_UNAVAILABLE"));
        assertThat(r.matchedRuleIds()).containsExactly("SCR-NAME-UNAVAILABLE");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECT");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_NAME_UNAVAILABLE");
        assertThat(r.output("failClosed", Boolean.class)).isTrue();
    }

    /** #379: when screening is down, a payment to another bank's account (SG_FAST_ACCOUNT) fails closed like SG_FAST. */
    @Test
    void anOtherBankAccountPaymentFailsClosedWhenScreeningIsDown(RuleSetUnderTest rules) {
        for (String status : new String[] {"UNAVAILABLE", "ERROR"}) {
            DecisionResult r = rules.evaluate(Map.of(
                    "paymentType", "SG_FAST_ACCOUNT",
                    "direction", "OUTBOUND",
                    "screeningStatus", status));
            assertThat(r.matchedRuleIds()).containsExactly("SCR-INSTANT-UNAVAILABLE-REJECT");
            assertThat(r.output("outcome", String.class)).isEqualTo("REJECT");
            assertThat(r.output("reasonCode", String.class)).isEqualTo("SCREENING_UNAVAILABLE");
            assertThat(r.output("failClosed", Boolean.class)).isTrue();
        }
    }
}
