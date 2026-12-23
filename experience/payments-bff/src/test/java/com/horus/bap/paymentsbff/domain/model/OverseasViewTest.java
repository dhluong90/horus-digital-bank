package com.horus.bap.paymentsbff.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import org.junit.jupiter.api.Test;

class OverseasViewTest {

    static final Money SGD = Money.ofMinor("SGD", 134250);
    static final OverseasView VIEW = new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_1", Money.ofMinor("USD", 100000));

    @Test
    void theVersionIsStableForTheSameViewAndOrder() {
        assertThat(VIEW.caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).isEqualTo(VIEW.caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).hasSize(32);
    }

    @Test
    void anyChangeOfWhatTheCustomerSawChangesTheVersion() {
        String v = VIEW.caseVersion("pmt_1", "SG_SWIFT_OUT", SGD);
        assertThat(new OverseasView("GB", "CHASUS33", "A*** K***", "***9012", "fxq_1", VIEW.creditAmount()).caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).isNotEqualTo(v);
        assertThat(new OverseasView("US", "CHASUS33", "A*** K***", "***9013", "fxq_1", VIEW.creditAmount()).caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).isNotEqualTo(v);
        assertThat(new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_2", VIEW.creditAmount()).caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).isNotEqualTo(v);
        assertThat(new OverseasView("US", "CHASUS33", "A*** K***", "***9012", "fxq_1", Money.ofMinor("USD", 100001)).caseVersion("pmt_1", "SG_SWIFT_OUT", SGD)).isNotEqualTo(v);
        assertThat(VIEW.caseVersion("pmt_1", "SG_SWIFT_OUT", Money.ofMinor("SGD", 134251))).isNotEqualTo(v);
        assertThat(VIEW.caseVersion("pmt_2", "SG_SWIFT_OUT", SGD)).isNotEqualTo(v);
        assertThat(VIEW.caseVersion("pmt_1", "SG_XB_PAYNOW", SGD)).isNotEqualTo(v);
    }

    @Test
    void thePayeeLineIsMaskedAndShowsTheCountry() {
        assertThat(VIEW.payeeLine()).isEqualTo("A*** K*** ***9012, US");
    }
}
