package com.horus.bap.payments.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import org.junit.jupiter.api.Test;

/** Startup guard: a bad signature-required-from override must stop the service, not loosen the control. */
class PaymentsV2PropertiesFloorTest {

    @Test
    void omittedFloorMeansNone() {
        assertThat(new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", null).signatureFloor()).isNull();
    }

    @Test
    void validFloorIsParsed() {
        assertThat(new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", "1000.00 SGD").signatureFloor())
                .isEqualTo(Money.of("SGD", "1000.00"));
    }

    @Test
    void blankFloorIsRefused() {
        assertThatThrownBy(() -> new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", "  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nonPositiveFloorIsRefused() {
        assertThatThrownBy(() -> new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", "0.00 SGD"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("positive");
    }

    @Test
    void unknownCurrencyIsRefused() {
        assertThatThrownBy(() -> new PaymentsV2Properties.PaymentType("INSTANT", true, "OPTIONAL", "1000.00 ZZZ"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown currency");
    }
}
