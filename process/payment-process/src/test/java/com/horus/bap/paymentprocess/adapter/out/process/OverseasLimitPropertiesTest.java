package com.horus.bap.paymentprocess.adapter.out.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** M6 (#334, #335): the daily totals of the two overseas types come from configuration; the defaults are the values the rule set used to hold. */
class OverseasLimitPropertiesTest {

    @Test
    void OVS_334_theDefaultsAreSgd1000ForPayNowCrossBorderAndSgd50000ForSwift() {
        var totals = OverseasLimitProperties.defaults().forTenant("bank-a");
        assertThat(totals.paynowCrossBorder().currency().toString()).isEqualTo("SGD");
        assertThat(totals.paynowCrossBorder().minorUnits()).isEqualTo(100_000);
        assertThat(totals.swiftOut().minorUnits()).isEqualTo(5_000_000);
    }

    @Test
    void OVS_334_aTenantOverridesOneTotalAndKeepsTheBankDefaultForTheOther() {
        var props = new OverseasLimitProperties("SGD", 100_000, 5_000_000,
                Map.of("bank-b", new OverseasLimitProperties.Tenant(null, 250_000L, null)));
        assertThat(props.forTenant("bank-b").paynowCrossBorder().minorUnits()).isEqualTo(250_000);
        assertThat(props.forTenant("bank-b").swiftOut().minorUnits()).isEqualTo(5_000_000);
        assertThat(props.forTenant("bank-a").paynowCrossBorder().minorUnits()).isEqualTo(100_000);
        assertThat(props.forTenant(null).swiftOut().minorUnits()).isEqualTo(5_000_000);
    }
}
