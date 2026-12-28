package com.horus.bap.paymentsbff.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RefusalWordingTest {

    /** #695: a payee kind the payment type does not take ends the case with its own words and its own code, nothing sent. */
    @Test
    void aPayeeKindTheTypeDoesNotTakeHasItsOwnWording() {
        assertThat(RefusalWording.publicCode("PROXY_KIND_NOT_ALLOWED")).isEqualTo("PROXY_KIND_NOT_ALLOWED");
        assertThat(RefusalWording.forCustomer("PROXY_KIND_NOT_ALLOWED")).contains("Nothing was sent").doesNotContain("NRIC", "UEN");
    }

    /** #701: a payment that ends unsent because its name check could not be renewed is told as a name check, whatever the reason was. */
    @Test
    void anEndedNameCheckKeepsItsCodeAndSaysThatNothingWasSent() {
        assertThat(RefusalWording.publicCode("PROXY_LOOKUP_EXPIRED")).isEqualTo("PROXY_LOOKUP_EXPIRED");
        assertThat(RefusalWording.forCustomer("PROXY_LOOKUP_EXPIRED"))
                .isEqualTo("The name check timed out. Nothing was sent. Check the name again.");
    }

    /** #716: a payment not confirmed in time is told in the words of the list of payments to confirm. */
    @Test
    void aPaymentNotConfirmedInTimeSaysThatTheTimeHasPassed() {
        assertThat(RefusalWording.forCustomer("STEP_UP_EXPIRED"))
                .isEqualTo("The time to confirm has passed. No money moved. Start the payment again.");
    }

    @Test
    void anUnknownCodeGetsTheGenericText() {
        assertThat(RefusalWording.forCustomer("SOMETHING_NEW")).isEqualTo(RefusalWording.GENERIC);
    }

    @Test
    void anUnknownCodeIsShownAsPaymentDeclinedWithTheGenericText() {
        assertThat(RefusalWording.publicCode("SOMETHING_NEW")).isEqualTo("PAYMENT_DECLINED");
        assertThat(RefusalWording.forCustomer("SOMETHING_NEW")).isEqualTo(RefusalWording.GENERIC);
    }

    @Test
    void lowerAndMixedCaseCodesCannotBypassTheAllowlist() {
        for (String code : List.of("aml_hit", "Fraud_x", "limit_exceeded", "Sanctions_Hit", "ACCOUNT_BLOCKED", "FRAUD_SUSPECTED")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo("PAYMENT_DECLINED");
            assertThat(RefusalWording.forCustomer(code)).isEqualTo(RefusalWording.GENERIC);
        }
        assertThat(RefusalWording.publicCode(null)).isNull();
    }

    @Test
    void anAllowlistedCodeIsShownAsIsWithItsWording() {
        assertThat(RefusalWording.publicCode("LIMIT_EXCEEDED")).isEqualTo("LIMIT_EXCEEDED");
    }

    @Test
    void newPayeeAndClosedCreditorWordingRevealNothingAboutTheControlOrTheAccount() {
        assertThat(RefusalWording.forCustomer("NEW_PAYEE_CAP_EXCEEDED"))
                .isEqualTo("This payment is over the limit for a new payee. No money moved. Lower the amount, or try again later.");
        assertThat(RefusalWording.forCustomer("CREDITOR_ACCOUNT_CLOSED"))
                .isEqualTo("The payment could not reach that account. No money moved. Check the details with the person you are paying.");
    }

    @Test
    void aLimitRefusalTellsTheCustomerWhy() {
        assertThat(RefusalWording.forCustomer("LIMIT_EXCEEDED"))
                .isEqualTo("This payment is over your limit. No money moved. Lower the amount or change your limit in Settings.");
    }

    /** #564: a payment over the per-payment limit is told apart from the daily limit, and the wording names the per-payment limit. */
    @Test
    void aPerPaymentLimitRefusalKeepsItsCodeAndNamesThePerPaymentLimit() {
        assertThat(RefusalWording.publicCode("PER_PAYMENT_LIMIT_EXCEEDED")).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(RefusalWording.forCustomer("PER_PAYMENT_LIMIT_EXCEEDED")).contains("per-payment limit").contains("No money moved");
    }

    /** AT-22: a refusal on a configured type names the daily limit that applied, from the figures the process recorded. */
    @Test
    void aDailyLimitRefusalNamesTheLimitAndWhatIsLeft() {
        var limit = new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 200_000), Money.ofMinor("SGD", 50_000), Money.ofMinor("SGD", 150_000),
                Instant.parse("2026-12-24T16:00:00Z"));

        assertThat(RefusalWording.forCustomer("LIMIT_EXCEEDED", limit)).isEqualTo(
                "This payment is over your daily limit of SGD 2,000.00 for this type of payment. You have SGD 1,500.00 left today. No money moved.");
    }

    @Test
    void aLimitFigureIsOnlyShownForALimitRefusal() {
        var limit = new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 200_000), Money.zero("SGD"), Money.ofMinor("SGD", 200_000), Instant.EPOCH);

        assertThat(RefusalWording.forCustomer("INSUFFICIENT_FUNDS", limit)).isEqualTo(RefusalWording.forCustomer("INSUFFICIENT_FUNDS"));
        assertThat(RefusalWording.forCustomer("LIMIT_EXCEEDED", null)).isEqualTo(RefusalWording.forCustomer("LIMIT_EXCEEDED"));
    }

    /** #317: a wrong bill reference is told in the BFF's own words, not as a declined payment. */
    @Test
    void billerAndPlanCodesKeepTheirOwnCodeSoTheCustomerIsToldWhatToFix() {
        for (String code : List.of("BILLER_REFERENCE_INVALID", "BILLER_NOT_FOUND", "BILLER_DIRECTORY_UNAVAILABLE", "PAYMENT_NOT_SCHEDULED",
                "STANDING_INSTRUCTION_NOT_FOUND", "STANDING_INSTRUCTION_STATE_CONFLICT", "RECALL_NOT_ALLOWED", "RECALL_WINDOW_PASSED")) {
            assertThat(RefusalWording.channelCode(code)).isEqualTo(code);
        }
    }

    @Test
    void moneyLockCodesAreOnTheAllowlistAndAnInventedOneIsNot() {
        for (String code : List.of("MONEY_LOCK_ALREADY_ON", "MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE", "MONEY_LOCK_NOT_FOUND",
                "MONEY_LOCK_STATE_CONFLICT", "FEATURE_NOT_ENABLED")) {
            assertThat(RefusalWording.channelCode(code)).isEqualTo(code);
        }
        assertThat(RefusalWording.channelCode("MONEY_LOCK_SCAM_SCORE_HIGH")).isEqualTo("PAYMENT_DECLINED");
    }

    @Test
    void controlRefusalsAreShownPlainlyAndAScreeningCauseIsNeverNamed() {
        assertThat(RefusalWording.publicCode("PAYMENT_TYPE_SUSPENDED")).isEqualTo("PAYMENT_TYPE_SUSPENDED");
        assertThat(RefusalWording.publicCode("PAYMENT_BLOCKED")).isEqualTo("PAYMENT_DECLINED");
        assertThat(RefusalWording.forCustomer("PAYMENT_BLOCKED")).isEqualTo(RefusalWording.GENERIC);
        for (String code : List.of("SANCTIONS_HIT", "SCREENING_UNAVAILABLE", "SCREENING_REVIEW_REQUIRED")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo("PAYMENT_DECLINED");
        }
    }

    @Test
    void everyOverseasRefusalHasFixedWordsThatNameNoCauseAndKeepTheirCode() {
        for (String code : List.of("CREDITOR_KIND_NOT_ALLOWED", "FX_QUOTE_REQUIRED", "FX_QUOTE_UNKNOWN", "FX_QUOTE_USED", "FX_QUOTE_EXPIRED", "FX_QUOTE_MISMATCH",
                "FX_QUOTE_NOT_APPLICABLE", "FX_PAIR_NOT_SUPPORTED", "CORRIDOR_NOT_AVAILABLE", "CORRIDOR_CAP_EXCEEDED", "CHARGE_BEARER_NOT_OFFERED",
                "PURPOSE_REQUIRED", "PURPOSE_NOT_ALLOWED", "BENEFICIARY_INCOMPLETE")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo(code);
            assertThat(RefusalWording.forCustomer(code)).contains("Nothing was sent").isNotEqualTo(RefusalWording.GENERIC);
        }
    }

    @Test
    void notScreenedAndTheOtherScreeningCodesAreShownAsOneNeutralRefusalThatNeverSaysScreening() {
        for (String code : List.of("NOT_SCREENED", "SCREENING_UNAVAILABLE", "SCREENING_REVIEW_REQUIRED", "SANCTIONS_HIT")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo("PAYMENT_DECLINED");
            assertThat(RefusalWording.forCustomer(code)).isEqualTo(RefusalWording.GENERIC)
                    .doesNotContainIgnoringCase("screen").doesNotContainIgnoringCase("sanction");
        }
    }

    @Test
    void aChangedCaseIsAChannelCodeWithItsOwnWords() {
        assertThat(RefusalWording.channelCode("CASE_CHANGED")).isEqualTo("CASE_CHANGED");
        assertThat(RefusalWording.wordingFor("CASE_CHANGED")).isPresent();
    }

    /** #628: the bank caps one payment at S$200; the type allows S$200,000 a day. */
    @Test
    void aRefusalByTheLimitForOnePaymentNamesItAndNeverSaysToday() {
        var limit = new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 500_000), Money.ofMinor("SGD", 138_500), Money.ofMinor("SGD", 361_500),
                Instant.EPOCH, Money.ofMinor("SGD", 20_000), Money.ofMinor("SGD", 20_000), false);

        assertThat(RefusalWording.forCustomer("PER_PAYMENT_LIMIT_EXCEEDED", limit))
                .isEqualTo("This payment is over your limit of SGD 200.00 for one payment of this type. No money moved. Send SGD 200.00 or less.");
        // a limit of zero leaves nothing to send, so no amount is offered
        var none = new PaymentStatus.LimitDetail(Money.ofMinor("SGD", 200_000), Money.zero("SGD"), Money.ofMinor("SGD", 200_000), Instant.EPOCH,
                Money.zero("SGD"), Money.zero("SGD"), false);
        assertThat(RefusalWording.forCustomer("PER_PAYMENT_LIMIT_EXCEEDED", none))
                .isEqualTo("This payment is over your limit of SGD 0.00 for one payment of this type. No money moved. Contact us if you need help.");
        // without figures the fixed wording gives none
        assertThat(RefusalWording.forCustomer("PER_PAYMENT_LIMIT_EXCEEDED", null))
                .isEqualTo("This payment is over the per-payment limit for this type of payment. No money moved. Lower the amount.");
    }
}
