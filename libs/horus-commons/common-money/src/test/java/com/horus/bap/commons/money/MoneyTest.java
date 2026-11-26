package com.horus.bap.commons.money;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void addsAtCurrencyScale() {
        Money sum = Money.of("SGD", "10.10").plus(Money.of("SGD", "0.20"));
        assertEquals(Money.of("SGD", "10.30"), sum);
        assertEquals(1030, sum.minorUnits());
    }

    @Test
    void minorUnitsRoundTrip() {
        assertEquals(Money.of("SGD", "5000.00"), Money.ofMinor("SGD", 500000));
    }

    @Test
    void refusesMixedCurrencies() {
        assertThrows(IllegalArgumentException.class, () -> Money.of("SGD", "1").plus(Money.of("USD", "1")));
    }

    @Test
    void refusesFractionsBelowTheMinorUnit() {
        assertThrows(IllegalArgumentException.class, () -> Money.of("SGD", "1.005"));
    }

    @Test
    void detectsNegative() {
        assertTrue(Money.of("SGD", "1").minus(Money.of("SGD", "2")).isNegative());
    }
}
