package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.config.OverseasProperties;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The checks of an overseas order that need no database: the IBAN of a British beneficiary, the corridor cap, and the startup guard of the config. */
class OverseasOrdersTest {

    @Test
    void anIbanIsAcceptedOnlyWithItsShapeAndCheckDigits() {
        assertThat(OverseasOrders.validIban("GB82WEST12345698765432")).isTrue();   // the ISO 13616 example for the UK
        assertThat(OverseasOrders.validIban("GB82WEST12345698765433")).as("one digit changed").isFalse();
        assertThat(OverseasOrders.validIban("gb82west12345698765432")).as("lower case is not the IBAN shape").isFalse();
        assertThat(OverseasOrders.validIban("GB82")).isFalse();
    }

    @Test
    void theCapIsReadOnTheConvertedAmountInTheDebitCurrencyAndAtTheCapIsAllowed() {
        var rules = new OverseasPolicy.Route(Money.of("SGD", "1000.00"), false, Map.of(), java.util.Set.of(), java.util.List.of("XB_PROXY"));
        assertThat(OverseasOrders.overCap(rules, Money.ofMinor("SGD", 100_000))).isFalse();
        assertThat(OverseasOrders.overCap(rules, Money.ofMinor("SGD", 100_001))).isTrue();
        assertThat(OverseasOrders.overCap(rules, Money.ofMinor("USD", 100))).as("another currency is never under the cap").isTrue();
        var noCap = new OverseasPolicy.Route(null, true, Map.of(), java.util.Set.of(), java.util.List.of());
        assertThat(OverseasOrders.overCap(noCap, Money.ofMinor("SGD", 999_999_999))).isFalse();
    }

    private static OverseasProperties.Route route(String cap) {
        return new OverseasProperties.Route(cap, false, Map.of(), java.util.List.of(), java.util.List.of());
    }

    private static OverseasProperties props(String country, String routeName, String cap, Map<String, OverseasProperties.Wording> wording) {
        var corridor = new OverseasProperties.Corridor("India", "INR", Map.of(routeName, route(cap)));
        return new OverseasProperties(Map.of("PAYNOW_XB", "XB_PAYNOW"), Map.of(country, corridor), 20, Duration.ofHours(1), Map.of(), wording,
                new OverseasProperties.Sweep(true, Duration.ofMinutes(1), Duration.ofSeconds(30), 50));
    }

    @Test
    void aMisspelledCorridorACapThatIsNotPositiveOrMissingNeutralWordsStopTheService() {
        Map<String, OverseasProperties.Wording> ok = Map.of("IN_PROGRESS", new OverseasProperties.Wording("In progress", "On its way."));
        assertThat(props("IN", "PAYNOW_XB", "1000.00 SGD", ok).policy().corridor("IN")).isPresent();
        assertThatThrownBy(() -> props("India", "PAYNOW_XB", "1000.00 SGD", ok)).hasMessageContaining("ISO 3166");
        assertThatThrownBy(() -> props("IN", "SWIFT", "1000.00 SGD", ok)).hasMessageContaining("not in payments.overseas.routes");
        assertThatThrownBy(() -> props("IN", "PAYNOW_XB", "0.00 SGD", ok)).hasMessageContaining("positive");
        assertThatThrownBy(() -> props("IN", "PAYNOW_XB", "1000.00 SGD", Map.of())).hasMessageContaining("IN_PROGRESS");
    }
}
