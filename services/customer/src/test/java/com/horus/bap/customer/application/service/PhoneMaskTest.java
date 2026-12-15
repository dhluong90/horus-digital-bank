package com.horus.bap.customer.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PhoneMaskTest {

    @Test
    void aSingaporeMobileKeepsTheCountryCodeAndTheLastFourDigits() {
        assertThat(PhoneMask.mask("+6591234567", 3, 4)).isEqualTo("+65 •••• 4567");
        assertThat(PhoneMask.mask("+65 9123 4567", 3, 4)).isEqualTo("+65 •••• 4567");
    }

    @Test
    void theMiddleDigitsAreNeverInTheResult() {
        assertThat(PhoneMask.mask("+6591234567", 3, 4)).doesNotContain("9123");
    }

    @Test
    void aNumberTooShortToHideAnythingIsHiddenCompletely() {
        assertThat(PhoneMask.mask("+659123", 3, 4)).isEqualTo("••••");
        assertThat(PhoneMask.mask(null, 3, 4)).isEqualTo("••••");
    }

    @Test
    void nothingVisibleHidesTheWholeNumber() {
        assertThat(PhoneMask.mask("+6591234567", 0, 0)).isEqualTo("••••");
    }
}
