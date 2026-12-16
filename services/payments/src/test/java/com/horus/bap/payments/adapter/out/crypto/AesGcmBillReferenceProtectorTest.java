package com.horus.bap.payments.adapter.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import org.junit.jupiter.api.Test;

class AesGcmBillReferenceProtectorTest {

    static final String CARD = "5555555555554444";
    final AesGcmBillReferenceProtector protector = new AesGcmBillReferenceProtector("unit-test-secret-0123456789-abcdefghij");

    @Test
    void aSealedCardNumberOpensForItsTenantAndShowsNothingOfTheNumber() {
        String sealed = protector.seal("bank-a", CARD);
        assertThat(sealed).doesNotContain(CARD, "4444");
        assertThat(protector.open("bank-a", sealed)).isEqualTo(CARD);
    }

    @Test
    void twoSealsOfTheSameNumberDiffer() {
        assertThat(protector.seal("bank-a", CARD)).isNotEqualTo(protector.seal("bank-a", CARD));
    }

    @Test
    void anotherTenantOrAnotherKeyCannotOpenIt() {
        String sealed = protector.seal("bank-a", CARD);
        assertThatThrownBy(() -> protector.open("bank-b", sealed)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AesGcmBillReferenceProtector("another-secret-0123456789-abcdefghijkl").open("bank-a", sealed))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theBlindIndexIsStablePerTenantAndKeyedAndDoesNotHoldTheNumber() {
        String index = protector.blindIndex("bank-a", CARD);
        assertThat(index).isEqualTo(protector.blindIndex("bank-a", " " + CARD + " ")).doesNotContain(CARD);
        assertThat(index).isNotEqualTo(protector.blindIndex("bank-b", CARD));
        assertThat(index).isNotEqualTo(new AesGcmBillReferenceProtector("another-secret-0123456789-abcdefghijkl").blindIndex("bank-a", CARD));
    }

    @Test
    void aShortKeyIsRefused() {
        assertThatThrownBy(() -> new AesGcmBillReferenceProtector("short")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maskKeepsTheLastFour() {
        assertThat(BillReferenceProtector.mask(CARD)).isEqualTo("************4444");
        assertThat(BillReferenceProtector.mask("123")).isEqualTo("****");
    }
}
