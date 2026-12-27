package com.horus.bap.payments.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** #695: an empty list of PayNow kinds must not open a payment type to every kind; the service refuses to start and names the type. */
class PaymentsV2PropertiesProxyMethodsTest {

    private static PaymentsV2Properties bind(Map<String, String> types) {
        Map<String, Object> source = new java.util.LinkedHashMap<>(types);
        source.put("payments.v2.valid-until.INSTANT", "PT15M");
        return new Binder(new MapConfigurationPropertySource(source)).bind("payments.v2", PaymentsV2Properties.class).get();
    }

    @Test
    void aListOfKindsIsKept() {
        PaymentsV2Properties p = bind(Map.of("payments.v2.payment-types.SG_FAMILY_ALLOWANCE.service-level", "INSTANT",
                "payments.v2.payment-types.SG_FAMILY_ALLOWANCE.proxy-methods", "PAYNOW_MOBILE"));
        assertThat(p.paymentTypes().get("SG_FAMILY_ALLOWANCE").proxyMethods()).containsExactly("PAYNOW_MOBILE");
    }

    @Test
    void anEmptyListStopsTheStartAndNamesTheType() {
        assertThatThrownBy(() -> bind(Map.of("payments.v2.payment-types.SG_FAMILY_ALLOWANCE.service-level", "INSTANT",
                "payments.v2.payment-types.SG_FAMILY_ALLOWANCE.proxy-methods", "")))
                .hasRootCauseMessage("payments.v2.payment-types.SG_FAMILY_ALLOWANCE.proxy-methods is empty: list the PayNow kinds the type takes"
                        + " or leave the setting out so that it takes none");
    }

    @Test
    void aTypeWithoutTheSettingBindsAsBefore() {
        PaymentsV2Properties p = bind(Map.of("payments.v2.payment-types.SG_FAST.service-level", "INSTANT"));
        assertThat(p.paymentTypes().get("SG_FAST").proxyMethods()).isNull();
    }
}
