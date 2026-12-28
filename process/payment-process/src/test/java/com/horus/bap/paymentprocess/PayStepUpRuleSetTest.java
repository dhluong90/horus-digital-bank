package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-step-up.yaml")
class PayStepUpRuleSetTest {

    private static Map<String, Object> inputs(
            String paymentType, long amountMinor, boolean payeeNew, int payeeAgeHours, String scamHint) {
        var map = new LinkedHashMap<String, Object>();
        map.put("paymentType", paymentType);
        map.put("amount", Money.ofMinor("SGD", amountMinor));
        map.put("payeeNew", payeeNew);
        map.put("payeeAgeHours", payeeAgeHours);
        map.put("scheduleOccurrence", "");
        map.put("ahead", "");
        map.put("scamHint", scamHint);
        return map;
    }

    @Test
    void allRuleRowsAreDeclared(RuleSetUnderTest rules) {
        assertThat(rules.ruleIds()).containsExactly(
                "SU-PLAN-OCCURRENCE-NO-PROMPT",
                "SU-DECIDED-WHEN-MADE",
                "SU-OWN-TRANSFER-SKIP",
                "SU-SIGN-FAST-P2P-BILL",
                "SU-SIGN-UNLISTED",
                "SU-SIGN-INTERNAL",
                "SU-SCAM-HINT",
                "SU-NEW-PAYEE-FLAG",
                "SU-NEW-PAYEE-AGE",
                "SU-P2P-FAST-THRESHOLD",
                "SU-BILL-THRESHOLD",
                "SU-INTERNAL-HIGH-AMOUNT",
                "SU-STEP-UP-UNLISTED",
                "SU-DEFAULT-NOT-REQUIRED");
    }

    @Test
    void aLaterOccurrenceOfAPlanIsNeverPromptedOnTheDayEvenForANewPayeeAboveTheThreshold(RuleSetUnderTest rules) {
        // Satish's S$1,500 monthly FAST payment to Tan Mei Ling: step-up was asked when the plan was created, not on the 1st of each month.
        var in = inputs("SG_FAST_ACCOUNT", 150_000, true, 1, "NONE");
        in.put("scheduleOccurrence", "3");
        DecisionResult r = rules.evaluate(in);
        assertThat(r.matchedRuleIds()).containsExactly("SU-PLAN-OCCURRENCE-NO-PROMPT");
        assertThat(r.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");

        in.put("scheduleOccurrence", "1");
        assertThat(rules.evaluate(in).output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
    }

    @Test
    void aPaymentForALaterDateIsDecidedWhenItIsMadeAndNotAgainOnItsDay(RuleSetUnderTest rules) {
        // S$1,000.00 to a payee never paid before: asked when it is made, not on its day (D-122).
        var in = inputs("SG_FAST_ACCOUNT", 100_000, true, 1, "NONE");
        assertThat(rules.evaluate(in).output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");

        in.put("ahead", "APPROVED");
        DecisionResult onTheDay = rules.evaluate(in);
        assertThat(onTheDay.matchedRuleIds()).containsExactly("SU-DECIDED-WHEN-MADE");
        assertThat(onTheDay.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");

        // its day came before the customer could be asked: asked then, like a payment made now
        in.put("ahead", "ASK_ON_THE_DAY");
        assertThat(rules.evaluate(in).output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
    }

    @Test
    void aPaymentStartedBeforeThisRuleSetWasDeployedIsStillAsked(RuleSetUnderTest rules) {
        // The running case keeps its process version, which does not send the new input.
        var in = inputs("SG_FAST_ACCOUNT", 100_000, true, 1, "NONE");
        in.remove("ahead");
        assertThat(rules.evaluate(in).output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
    }

    @Test
    void ownTransferDoesNotRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("OWN_TRANSFER", 500_000, true, 1, "NEW_PAYEE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-OWN-TRANSFER-SKIP");
        assertThat(r.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("NONE");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    @Test
    void scamHintTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 20_000, false, 120, "HIGH_AMOUNT_NEW_PAYEE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-SCAM-HINT");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    @Test
    void newPayeeFlagTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 10_000, true, 72, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-FLAG");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    @Test
    void recentlyAddedPayeeUnder24HoursTriggersStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_FAST", 10_000, false, 12, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-AGE");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    @Test
    void p2pAndFastAtOrAboveThresholdRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 100_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-P2P-FAST-THRESHOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    @Test
    void billPaymentAtOrAboveThresholdRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("BILL_PAYMENT", 150_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-BILL-THRESHOLD");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    @Test
    void highAmountInternalTransferRequiresStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("INTERNAL_TRANSFER", 500_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-INTERNAL-HIGH-AMOUNT");
        assertThat(r.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("PASSKEY");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
    }

    /** One cent to a new payee asks for the code, whatever the way to pay; the same cent to a known payee does not. */
    @Test
    void aNewPayeeAsksFromTheFirstCent(RuleSetUnderTest rules) {
        for (String type : java.util.List.of("INTERNAL_TRANSFER", "SG_P2P", "SG_FAMILY_ALLOWANCE", "SG_FAST", "SG_FAST_ACCOUNT")) {
            assertThat(rules.evaluate(inputs(type, 1, true, 100_000, "NONE")).matchedRuleIds()).as(type).containsExactly("SU-NEW-PAYEE-FLAG");
            assertThat(rules.evaluate(inputs(type, 1, false, 100_000, "NONE")).matchedRuleIds()).as(type)
                    .containsExactly("SU-DEFAULT-NOT-REQUIRED");
        }
    }

    @Test
    void lowValueEstablishedPayeeDoesNotRequireStepUp(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(inputs("SG_P2P", 50_000, false, 120, "NONE"));
        assertThat(r.matchedRuleIds()).containsExactly("SU-DEFAULT-NOT-REQUIRED");
        assertThat(r.output("outcome", String.class)).isEqualTo("NOT_REQUIRED");
        assertThat(r.output("authMethod", String.class)).isEqualTo("NONE");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("OK");
    }

    /** #379: a payment to another bank's account (SG_FAST_ACCOUNT) asks for step-up exactly as SG_FAST does. */
    @Test
    void anOtherBankAccountPaymentHitsTheSameStepUpRules(RuleSetUnderTest rules) {
        DecisionResult newPayee = rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, true, 0, "NONE"));
        assertThat(newPayee.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-FLAG");
        assertThat(newPayee.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");

        DecisionResult recent = rules.evaluate(inputs("SG_FAST_ACCOUNT", 10_000, false, 12, "NONE"));
        assertThat(recent.matchedRuleIds()).containsExactly("SU-NEW-PAYEE-AGE");
        assertThat(recent.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");

        assertThat(rules.evaluate(inputs("SG_FAST_ACCOUNT", 100_000, false, 240, "NONE")).matchedRuleIds())
                .isEqualTo(rules.evaluate(inputs("SG_FAST", 100_000, false, 240, "NONE")).matchedRuleIds());
    }

    /** #301: S$3,000.00 or more to another person is signed over amount and payee; S$2,999.99 only asks for step-up. */
    @Test
    void threeThousandOrMoreAsksForSigningAndJustBelowAsksForStepUp(RuleSetUnderTest rules) {
        DecisionResult signing = rules.evaluate(inputs("SG_FAST", 300_000, false, 240, "NONE"));
        assertThat(signing.matchedRuleIds()).containsExactly("SU-SIGN-FAST-P2P-BILL");
        assertThat(signing.output("outcome", String.class)).isEqualTo("SIGNING_REQUIRED");
        assertThat(signing.output("authKind", String.class)).isEqualTo("SIGNING");

        DecisionResult stepUp = rules.evaluate(inputs("SG_FAST", 299_999, false, 240, "NONE"));
        assertThat(stepUp.output("outcome", String.class)).isEqualTo("STEP_UP_REQUIRED");
        assertThat(stepUp.output("authKind", String.class)).isEqualTo("STEP_UP");
    }

    /** #301: a new payee with a small amount asks for step-up, not signing; a new payee with S$3,000.00 signs. */
    @Test
    void aNewPayeeAskedForStepUpUnlessTheAmountCallsForSigning(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs("SG_P2P", 5_000, true, 0, "NONE")).output("authKind", String.class)).isEqualTo("STEP_UP");
        assertThat(rules.evaluate(inputs("SG_P2P", 300_000, true, 0, "NONE")).output("authKind", String.class)).isEqualTo("SIGNING");
    }

    /** #301: internal transfers sign from S$10,000.00; an own-account transfer never asks. */
    @Test
    void internalTransfersSignFromTenThousandAndOwnTransfersNeverAsk(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs("INTERNAL_TRANSFER", 1_000_000, false, 240, "NONE")).output("outcome", String.class))
                .isEqualTo("SIGNING_REQUIRED");
        assertThat(rules.evaluate(inputs("INTERNAL_TRANSFER", 999_999, false, 240, "NONE")).output("outcome", String.class))
                .isEqualTo("STEP_UP_REQUIRED");
        assertThat(rules.evaluate(inputs("OWN_TRANSFER", 5_000_000, false, 240, "NONE")).output("authKind", String.class)).isEqualTo("NONE");
    }

    /** An's design-review requirement: no answer the customer can see says why, and no answer differs by the row that matched. */
    @Test
    void everyConfirmationAnswerIsGeneric(RuleSetUnderTest rules) {
        var answers = new java.util.HashSet<String>();
        for (var in : java.util.List.of(
                inputs("SG_P2P", 5_000, true, 0, "NONE"), inputs("SG_FAST", 120_000, false, 240, "NONE"),
                inputs("SG_FAST", 300_000, false, 240, "NONE"), inputs("SG_P2P", 20_000, false, 120, "HIGH_AMOUNT_NEW_PAYEE"),
                inputs("INTERNAL_TRANSFER", 600_000, false, 240, "NONE"))) {
            DecisionResult r = rules.evaluate(in);
            answers.add(r.output("reasonCode", String.class) + "|" + r.output("reasonMessage", String.class));
        }
        assertThat(answers).containsExactly("CONFIRMATION_REQUIRED|Please confirm to continue.");
    }

    /** Review fix (#301, An): every bank-a payment type outside the listed vocabulary fails closed. S$50,000.00 signs, S$2,999.99 and S$1.00 ask for step-up. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SG_INTERNAL_THIRD_PARTY", "SG_BILL", "SG_XB_PAYNOW", "SG_SWIFT_OUT", "SG_SOMETHING_NEW"})
    void aPaymentTypeTheRuleSetDoesNotListFailsClosed(String paymentType, RuleSetUnderTest rules) {
        DecisionResult large = rules.evaluate(inputs(paymentType, 5_000_000, false, 240, "NONE"));
        assertThat(large.matchedRuleIds()).containsExactly("SU-SIGN-UNLISTED");
        assertThat(large.output("authKind", String.class)).isEqualTo("SIGNING");
        assertThat(rules.evaluate(inputs(paymentType, 300_000, false, 240, "NONE")).output("authKind", String.class)).isEqualTo("SIGNING");

        DecisionResult below = rules.evaluate(inputs(paymentType, 299_999, false, 240, "NONE"));
        assertThat(below.matchedRuleIds()).containsExactly("SU-STEP-UP-UNLISTED");
        assertThat(below.output("authKind", String.class)).isEqualTo("STEP_UP");
        assertThat(below.output("reasonCode", String.class)).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(rules.evaluate(inputs(paymentType, 100, false, 240, "NONE")).output("authKind", String.class)).isEqualTo("STEP_UP");
    }

    /** The profile's own-account type is an own-account transfer: it never asks. */
    @Test
    void anOwnAccountProfileTypeNeverAsks(RuleSetUnderTest rules) {
        assertThat(rules.evaluate(inputs("SG_INTERNAL_OWN", 5_000_000, false, 240, "NONE")).output("authKind", String.class)).isEqualTo("NONE");
    }
}
