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
    void sensitiveCodesGetTheGenericTextAndNeverNameThemselves() {
        for (String code : List.of("FRAUD_SUSPECTED", "REGULATORY_REASON", "SANCTIONS_HIT", "AML_REVIEW", "ACCOUNT_BLOCKED")) {
            assertThat(RefusalWording.forCustomer(code)).isEqualTo(RefusalWording.GENERIC).doesNotContain(code);
        }
    }

    @Test
    void closedAndInvalidCreditorAccountsHaveSpecificWording() {
        assertThat(RefusalWording.forCustomer("CREDITOR_ACCOUNT_CLOSED"))
                .isEqualTo("The receiving account is closed. No money moved. Check the details with the person you are paying.");
        assertThat(RefusalWording.forCustomer("CREDITOR_ACCOUNT_INVALID"))
                .isEqualTo("The receiving account details are not valid. No money moved. Check the account number and try again.");
    }

    @Test
    void sensitiveCodesAreShownToTheChannelAsPaymentDeclined() {
        for (String code : List.of("FRAUD_SUSPECTED", "REGULATORY_REASON", "SANCTIONS_HIT", "AML_REVIEW")) {
            assertThat(RefusalWording.publicCode(code)).isEqualTo("PAYMENT_DECLINED");
        }
        assertThat(RefusalWording.publicCode("LIMIT_EXCEEDED")).isEqualTo("LIMIT_EXCEEDED");
        assertThat(RefusalWording.publicCode(null)).isNull();
    }

    @Test
    void aLimitRefusalTellsTheCustomerWhy() {
        assertThat(RefusalWording.forCustomer("LIMIT_EXCEEDED"))
                .isEqualTo("This payment is over your limit. No money moved. Lower the amount or change your limit in Settings.");
    }
}
