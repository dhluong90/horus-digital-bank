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
        return new OverseasProperties.Route(cap, false, Map.of(), java.util.List.of(), java.util.List.of(), null, java.util.List.of());
    }

    private static OverseasProperties props(String country, String routeName, String cap, Map<String, OverseasProperties.Wording> wording) {
        var corridor = new OverseasProperties.Corridor("India", "INR", Map.of(routeName, route(cap)));
        return new OverseasProperties(Map.of("PAYNOW_XB", "XB_PAYNOW"), Map.of(country, corridor), 20, Duration.ofHours(1), Map.of(), Map.of(),
                Duration.ofMinutes(3), wording,
                new OverseasProperties.Sweep(true, Duration.ofMinutes(1), Duration.ofSeconds(30), 50));
    }

    @Test
    void anAbaRoutingNumberNeedsNineDigitsAndTheChecksum() {
        assertThat(OverseasOrders.validAba("021000021")).as("JPMorgan Chase, New York").isTrue();
        assertThat(OverseasOrders.validAba("021000022")).as("one digit changed").isFalse();
        assertThat(OverseasOrders.validAba("02100002")).isFalse();
        assertThat(OverseasOrders.validAba("0210000AB")).isFalse();
    }

    @Test
    void aNameIsShownByTheFirstLetterOfEachWord() {
        assertThat(OverseasOrders.maskName("Jane Roe")).isEqualTo("J*** R**");
        assertThat(OverseasOrders.maskName("  Nguyen   Van An ")).isEqualTo("N***** V** A*");
    }

    @Test
    void aSwiftPaymentIsDueFiveWorkingDaysAfterItWasSentNotFiveDaysOnTheWallClock() {
        var zone = java.time.ZoneId.of("Asia/Singapore");
        // Sg calendar: weekend Saturday and Sunday, Friday 25 December 2026 a holiday
        var calendar = new com.horus.bap.payments.domain.model.v2.BusinessCalendar(
                java.util.Set.of(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY), java.util.Set.of(java.time.LocalDate.of(2026, 12, 25)));
        var policy = new OverseasPolicy(Map.of("SWIFT", "SWIFT"), Map.of(), 20, Map.of("XB_PAYNOW", Duration.ofMinutes(60)), Map.of("SWIFT", 5), Map.of());
        java.time.Instant fridayNine = java.time.ZonedDateTime.of(2026, 12, 18, 9, 0, 0, 0, zone).toInstant();
        // Mon 21, Tue 22, Wed 23, Thu 24, then the holiday and the weekend: Monday 28 December, same time of day
        assertThat(policy.dueAt("SWIFT", fridayNine, zone, calendar)).contains(java.time.ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, zone).toInstant());
        // a level with elapsed time only is wall-clock
        assertThat(policy.dueAt("XB_PAYNOW", fridayNine, zone, calendar)).contains(fridayNine.plus(Duration.ofMinutes(60)));
        assertThat(policy.dueAt("INSTANT", fridayNine, zone, calendar)).isEmpty();
    }

    @Test
    void aQuoteHoldAboveTheCeilingStopsTheService() {
        var route = new OverseasProperties.Route("1000.00 SGD", false, Map.of(), java.util.List.of(), java.util.List.of("XB_PROXY"),
                Duration.ofSeconds(181), java.util.List.of());
        var corridor = new OverseasProperties.Corridor("India", "INR", Map.of("PAYNOW_XB", route));
        assertThatThrownBy(() -> new OverseasProperties(Map.of("PAYNOW_XB", "XB_PAYNOW"), Map.of("IN", corridor), 20, Duration.ofHours(1), Map.of(),
                Map.of(), Duration.ofMinutes(3), Map.of("IN_PROGRESS", new OverseasProperties.Wording("In progress", "On its way.")),
                new OverseasProperties.Sweep(true, Duration.ofMinutes(1), Duration.ofSeconds(30), 50))).hasMessageContaining("quote-validity");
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
