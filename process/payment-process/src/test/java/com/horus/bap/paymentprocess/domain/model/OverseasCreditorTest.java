package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** M6 (#334, #335): the overseas creditor Satish types for Jane Smith at Chase, and what a bad one is refused for. */
class OverseasCreditorTest {

    private static OverseasCreditor jane(String country, String name, String quoteId, String purpose) {
        return OverseasCreditor.of(country, Map.of("name", name, "accountNumber", "123456789012"),
                Map.of("bic", "CHASUS33", "name", "JPMorgan Chase"), quoteId, Money.ofMinor("USD", 100_000), "SHA", purpose, null);
    }

    @Test
    void OVS_334_theCreditorShowsOnlyMaskedNameAndAccount() {
        OverseasCreditor c = jane("US", "Jane Smith", "fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFB", "FAMT");
        assertThat(c.maskedName()).isEqualTo("J*** S***");
        assertThat(c.maskedAccount()).isEqualTo("***9012");
        assertThat(c.toString()).doesNotContain("Jane Smith", "123456789012");
    }

    @Test
    void OVS_334_everyBankIdentifierIsOfferedToScreeningNotOneLabel() {
        OverseasCreditor c = OverseasCreditor.of("US", Map.of("name", "Jane Smith", "accountNumber", "123456789012"),
                Map.of("name", "Friendly Trading Bank", "bic", "CHASUS33", "localClearingCode", "021000021"), "fxq_1",
                Money.ofMinor("USD", 100_000), "SHA", "FAMT", null);
        assertThat(c.bankIdentifiers()).containsOnly(Map.entry("name", "Friendly Trading Bank"), Map.entry("bic", "CHASUS33"),
                Map.entry("localClearingCode", "021000021"));
        PaymentCase pc = PaymentCase.openOverseas("bank-a", "pmt_1", "C-1", "SG_SWIFT_OUT", "100-1", "SWIFT", c, "{}", Money.ofMinor("SGD", 100),
                null, "e2e", "uetr", java.time.Instant.now());
        assertThat(pc.overseasBankIds()).isEqualTo(c.bankIdentifiers());
    }

    @Test
    void OVS_334_aMapRoundTripKeepsEveryField() {
        OverseasCreditor c = jane("US", "Jane Smith", "fxq_1", "FAMT");
        assertThat(OverseasCreditor.fromMap(c.toMap())).isEqualTo(c);
    }

    @Test
    void OVS_334_aProxyLookupIdIsJoinedIntoTheProxyOfAPayNowBeneficiary() {
        OverseasCreditor c = OverseasCreditor.of("IN", Map.of("name", "Anand Kumar", "proxy", Map.of("method", "VPA", "value", "anand@okbank")),
                Map.of("name", "State Bank of India"), "fxq_2", Money.ofMinor("INR", 3_100_000), "SHA", "FAMT", "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
        assertThat(c.beneficiary().get("proxy").toString()).contains("pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
    }

    @Test
    void OVS_334_aCountryThatIsNotTwoCapitalLettersIsRefused() {
        assertThatThrownBy(() -> jane("usa", "Jane Smith", "fxq_1", "FAMT")).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_334_aPurposeThatIsNotFourCapitalLettersIsRefused() {
        assertThatThrownBy(() -> jane("US", "Jane Smith", "fxq_1", "family support")).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_334_aControlCharacterInTheNameIsRefused() {
        assertThatThrownBy(() -> jane("US", "Jane\nSmith", "fxq_1", "FAMT")).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_334_aQuoteIdOver64CharactersIsRefused() {
        assertThatThrownBy(() -> jane("US", "Jane Smith", "q".repeat(65), "FAMT")).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_334_aBeneficiaryWithoutANameIsRefused() {
        assertThatThrownBy(() -> OverseasCreditor.of("US", Map.of("accountNumber", "123456789012"), Map.of("bic", "CHASUS33"), "fxq_1",
                Money.ofMinor("USD", 100_000), "SHA", "FAMT", null)).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_334_theRefusalsOfPaymentsHaveFixedWordingAndAnyQuoteCodeRefuses() {
        assertThat(OverseasRefusals.refuses("FX_QUOTE_EXPIRED")).isTrue();
        assertThat(OverseasRefusals.refuses("FX_QUOTE_SOMETHING_NEW")).isTrue();
        assertThat(OverseasRefusals.refuses("CREDITOR_KIND_NOT_ALLOWED")).isTrue();
        assertThat(OverseasRefusals.refuses("LIMIT_EXCEEDED")).isFalse();
        assertThat(OverseasRefusals.wording("FX_QUOTE_EXPIRED")).hasValueSatisfying(w -> assertThat(w).contains("rate").doesNotContain("FX_QUOTE"));
        assertThat(OverseasRefusals.wording("CREDITOR_KIND_NOT_ALLOWED")).isPresent();
        assertThat(OverseasRefusals.wording("SOMETHING_ELSE")).isEmpty();
    }

    @Test
    void aPayNowLinkWithANameCheckDropsTheNameOfTheRequestAndTakesTheOneOfTheCheck() {
        OverseasCreditor c = OverseasCreditor.of("IN", Map.of("name", "Someone Else", "proxy", Map.of("method", "XB_PROXY", "value", "+919876543210")),
                null, "fxq_2", Money.ofMinor("INR", 637_200), "SHA", null, "pxl_1");
        assertThat(c.beneficiary()).doesNotContainKey("name");
        assertThat(c.proxyLookupId()).isEqualTo("pxl_1");
        assertThat(c.withBeneficiaryName("Rohan Kapoor").beneficiary()).containsEntry("name", "Rohan Kapoor");
    }
}
