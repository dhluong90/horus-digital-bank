package com.horus.bap.paymentsbff.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RefusalWordingTest {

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
        assertThat(RefusalWording.forCustomer("PAYMENT_BLOCKED")).startsWith("This payment cannot be made right now. Nothing was sent.");
        for (String code : List.of("SANCTIONS_HIT", "SCREENING_UNAVAILABLE", "SCREENING_REVIEW_REQUIRED")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo("PAYMENT_DECLINED");
        }
    }
}
