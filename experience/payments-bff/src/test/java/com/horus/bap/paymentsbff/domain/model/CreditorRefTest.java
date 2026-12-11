package com.horus.bap.paymentsbff.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The same references payments rebuilds from its stored order ("Signing an order", services/payments/README.md). */
class CreditorRefTest {

    @Test
    void anAccountAtAnotherBankIsPrefixedWithItsBankCode() {
        assertThat(CreditorRef.of("0123456789", "DBSSSGSG")).isEqualTo("DBSSSGSG:0123456789");
    }

    @Test
    void anAccountAtThisBankIsTheAccountNumberAlone() {
        assertThat(CreditorRef.of("100-200002-9", null)).isEqualTo("100-200002-9");
        assertThat(CreditorRef.of("100-200002-9", " ")).isEqualTo("100-200002-9");
    }
}
