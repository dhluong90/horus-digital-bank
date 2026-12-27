package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** #291: Satish types Lim Mei Ling's account 0123456789 at DBS (DBSSSGSG). */
class ExternalCreditorTest {

    @Test
    void spacesAroundEachValueAreRemoved() {
        ExternalCreditor c = ExternalCreditor.of(" 0123456789 ", " DBSSSGSG", "Lim Mei Ling  ");
        assertThat(c.accountNumber()).isEqualTo("0123456789");
        assertThat(c.bankCode()).isEqualTo("DBSSSGSG");
        assertThat(c.name()).isEqualTo("Lim Mei Ling");
    }

    @Test
    void namesWithAccentsAndCommonPunctuationAreAccepted() {
        assertThat(ExternalCreditor.of("0123456789", "DBSSSGSG", "Nguyễn Thị Ánh-Dương").name()).isEqualTo("Nguyễn Thị Ánh-Dương");
        assertThat(ExternalCreditor.of("0123456789", "DBSSSGSG", "Tan & Sons (Pte.) Ltd, O'Neil/Lim").name())
                .startsWith("Tan & Sons");
    }

    @Test
    void eachValueHasTheContractLengthLimit() {
        assertThat(ExternalCreditor.of("1".repeat(34), "B".repeat(11), "L".repeat(140))).isNotNull();
        assertInvalid("1".repeat(35), "DBSSSGSG", "Lim Mei Ling", "accountNumber");
        assertInvalid("0123456789", "B".repeat(12), "Lim Mei Ling", "bankCode");
        assertInvalid("0123456789", "DBSSSGSG", "L".repeat(141), "name");
    }

    @Test
    void anOwnBankAccountNumberTheNameCheckAcceptedIsAcceptedOnPay() {
        assertThat(ExternalCreditor.of("100-300001-5", "HORUSSGSG", "Rohan Nair").accountNumber()).isEqualTo("100-300001-5");
        assertInvalid("-100-3", "HORUSSGSG", "Rohan Nair", "accountNumber");
        assertInvalid("100--3", "HORUSSGSG", "Rohan Nair", "accountNumber");
        assertInvalid("100-3-", "HORUSSGSG", "Rohan Nair", "accountNumber");
    }

    @Test
    void lineBreaksTabsAndOtherControlCharactersAreRefused() {
        assertInvalid("0123456789", "DBSSSGSG", "Lim Mei Ling\nMallory", "name");
        assertInvalid("0123456789", "DBSSSGSG", "Lim Mei Ling\r", "name");
        assertInvalid("0123456789", "DBSSSGSG", "\nLim Mei Ling", "name");
        assertInvalid("0123456789", "DBSSSGSG", "Lim\tMei", "name");
        assertInvalid("0123456789", "DBSSSGSG", "Lim\u0000Mei", "name");
        assertInvalid("0123456789", "DBSSSGSG", "Lim‮Mei", "name");
        assertInvalid("01234\r\n56789", "DBSSSGSG", "Lim Mei Ling", "accountNumber");
        assertInvalid("0123456789", "DBSS\nSGSG", "Lim Mei Ling", "bankCode");
    }

    @Test
    void missingAndBlankValuesAreRefused() {
        assertInvalid(null, "DBSSSGSG", "Lim Mei Ling", "accountNumber");
        assertInvalid("0123456789", "  ", "Lim Mei Ling", "bankCode");
        assertInvalid("0123456789", "DBSSSGSG", "", "name");
    }

    @Test
    void aNameNotInUnicodeNormalFormCIsRefused() {
        assertInvalid("0123456789", "DBSSSGSG", "Nguyễn", "name");
    }

    @Test
    void theRefusalNeverEchoesTheTypedValue() {
        assertThatThrownBy(() -> ExternalCreditor.of("0123456789", "DBSSSGSG", "Mallory\nINFO forged"))
                .hasMessageNotContaining("Mallory");
    }

    @Test
    void theNameAndAccountNumberAreMasked() {
        ExternalCreditor c = ExternalCreditor.of("0123456789", "DBSSSGSG", "Lim Mei Ling");
        assertThat(c.maskedName()).isEqualTo("L*** M*** L***");
        assertThat(c.maskedAccountNumber()).isEqualTo("***6789");
        assertThat(ExternalCreditor.maskAccountNumber("6789")).isEqualTo("***");
        assertThat(c.toString()).doesNotContain("0123456789", "Lim Mei Ling");
    }

    @Test
    void aPaymentCaseNeverPrintsTheTypedNameOrTheOtherBanksAccountNumber() {
        PaymentCase c = PaymentCase.open("bank-a", "pay_1", "C-1001", "SG_FAST_ACCOUNT", "acc_1", "0123456789", "DBSSSGSG",
                "Lim Mei Ling", Money.ofMinor("SGD", 12_000), "Dinner", null, "uetr-1", Instant.parse("2026-12-09T02:00:00Z"));
        assertThat(c.toString()).contains("***6789", "L*** M*** L***").doesNotContain("0123456789", "Lim Mei Ling");
    }

    private static void assertInvalid(String accountNumber, String bankCode, String name, String field) {
        assertThatThrownBy(() -> ExternalCreditor.of(accountNumber, bankCode, name))
                .isInstanceOfSatisfying(ExternalCreditor.Invalid.class, e -> assertThat(e.field()).isEqualTo(field));
    }

    @Test
    void anAccountOfThisBankHasNoNameUntilTheBankReadsItAndAMaskedPlanNameIsNoName() {
        assertThat(ExternalCreditor.unnamed("100-300001-5", "HORUSSGSG").name()).isNull();
        assertThat(ExternalCreditor.ofPlan("100-300001-5", "HORUSSGSG", "Rohan N***").name()).isNull();
        assertThat(ExternalCreditor.ofPlan("0123456789", "DBSSSGSG", "Lim Mei Ling").name()).isEqualTo("Lim Mei Ling");
        assertInvalid("0123456789", "DBSSSGSG", null, "name");
        assertInvalid("0123456789", "DBSSSGSG", "Lim M***", "name");
    }
}
