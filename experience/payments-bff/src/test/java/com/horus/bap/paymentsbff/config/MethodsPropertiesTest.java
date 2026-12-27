package com.horus.bap.paymentsbff.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** The ways to pay as a bank configures them (#681, #682). */
class MethodsPropertiesTest {

    private static MethodsProperties bind(Map<String, String> settings) {
        Map<String, String> all = new LinkedHashMap<>(Map.of("payments-bff.methods.channel-types.PAYNOW_PROXY", "SG_P2P"));
        settings.forEach((k, v) -> all.put("payments-bff.methods." + k, v));
        return new Binder(new MapConfigurationPropertySource(all)).bind("payments-bff.methods", MethodsProperties.class).get();
    }

    @Test
    void anyTypeABankAddsIsNamedByItsSettingsAlone() {
        MethodsProperties p = bind(Map.of("channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "proxy-types", "SCHOOL_FEES", "names.SCHOOL_FEES", "School fees", "proxy-methods.SCHOOL_FEES", "PAYNOW_UEN"));
        assertThat(p.names()).containsExactly(Map.entry("SCHOOL_FEES", "School fees"));
        assertThat(p.nameOfPaymentType("SG_SCHOOL_FEES")).isEqualTo("School fees");
        assertThat(p.nameOfPaymentType("SG_P2P")).isNull();
        assertThat(p.nameOfPaymentType(null)).isNull();
    }

    @Test
    void anAddedTypeWithoutANameStopsTheStart() {
        assertThatThrownBy(() -> bind(Map.of("channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "proxy-types", "SCHOOL_FEES")))
                .rootCause().hasMessageContaining("payments-bff.methods.names").hasMessageContaining("SCHOOL_FEES");
    }

    @Test
    void aBankThatLeavesAShippedTypeOutOfProxyTypesStillStartsAndTheTypeHasNoName() {
        // The bank's settings merge with the shipped maps: only the list of proxy types is replaced.
        MethodsProperties p = bind(Map.of("channel-types.FAMILY_ALLOWANCE", "SG_FAMILY_ALLOWANCE", "names.FAMILY_ALLOWANCE", "Family allowance",
                "channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "names.SCHOOL_FEES", "School fees", "proxy-methods.SCHOOL_FEES", "PAYNOW_UEN", "proxy-types", "SCHOOL_FEES"));
        assertThat(p.names()).containsExactly(Map.entry("SCHOOL_FEES", "School fees"));
        assertThat(p.nameOfPaymentType("SG_FAMILY_ALLOWANCE")).isNull();
    }

    @Test
    void directDebitsAreNotOfferedUnlessTheBankSaysSo() {
        assertThat(bind(Map.of()).directDebits()).isFalse();
        assertThat(bind(Map.of("direct-debits", "true")).directDebits()).isTrue();
    }

    @Test
    void anAddedTypeTakesOnlyTheProxyKindsTheBankGivesIt() {
        MethodsProperties p = bind(Map.of("channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "proxy-types", "SCHOOL_FEES", "names.SCHOOL_FEES", "School fees",
                "proxy-methods.SCHOOL_FEES", "PAYNOW_UEN,PAYNOW_NRIC"));
        assertThat(p.proxyMethods()).containsExactly(Map.entry("SCHOOL_FEES", List.of("PAYNOW_UEN", "PAYNOW_NRIC")));
    }

    @Test
    void anAddedTypeWithNoProxyKindOrAnUnknownOneStopsTheStart() {
        assertThatThrownBy(() -> bind(Map.of("channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "proxy-types", "SCHOOL_FEES", "names.SCHOOL_FEES", "School fees")))
                .rootCause().hasMessageContaining("payments-bff.methods.proxy-methods").hasMessageContaining("SCHOOL_FEES");
        assertThatThrownBy(() -> bind(Map.of("channel-types.SCHOOL_FEES", "SG_SCHOOL_FEES", "proxy-types", "SCHOOL_FEES", "names.SCHOOL_FEES", "School fees",
                "proxy-methods.SCHOOL_FEES", "PAYNOW_MOBLE"))).rootCause().hasMessageContaining("PAYNOW_MOBLE");
    }

    /** An added type gives its name to its payment type, so sharing one would rename payments of another type (#682). */
    private static Map<String, String> schoolFeesOver(String paymentType, Map<String, String> more) {
        Map<String, String> settings = new LinkedHashMap<>(Map.of("channel-types.SCHOOL_FEES", paymentType, "proxy-types", "SCHOOL_FEES",
                "names.SCHOOL_FEES", "School fees", "proxy-methods.SCHOOL_FEES", "PAYNOW_UEN"));
        settings.putAll(more);
        return settings;
    }

    @Test
    void anAddedTypeOverThePaymentTypeOfABuiltInTypeStopsTheStart() {
        // SG_P2P is behind PAYNOW_PROXY in the settings; bills and transfers inside the bank have no line there
        for (String taken : List.of("SG_P2P", "SG_BILL", "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY")) {
            assertThatThrownBy(() -> bind(schoolFeesOver(taken, Map.of()))).as(taken)
                    .rootCause().hasMessageContaining("payments-bff.methods.channel-types").hasMessageContaining("SCHOOL_FEES").hasMessageContaining(taken);
        }
        // Also when the bank puts its own payment type behind a built-in type
        assertThatThrownBy(() -> bind(schoolFeesOver("SG_OWN_PAYNOW", Map.of("channel-types.PAYNOW_PROXY", "SG_OWN_PAYNOW"))))
                .rootCause().hasMessageContaining("SG_OWN_PAYNOW");
    }

    @Test
    void twoAddedTypesOverOnePaymentTypeStopTheStart() {
        assertThatThrownBy(() -> bind(schoolFeesOver("SG_SCHOOL_FEES", Map.of("channel-types.CLUB_FEES", "SG_SCHOOL_FEES", "names.CLUB_FEES", "Club fees",
                "proxy-methods.CLUB_FEES", "PAYNOW_UEN", "proxy-types", "SCHOOL_FEES,CLUB_FEES"))))
                .rootCause().hasMessageContaining("SCHOOL_FEES").hasMessageContaining("CLUB_FEES").hasMessageContaining("SG_SCHOOL_FEES");
    }

    @Test
    void aShippedTypeTheBankNoLongerListsDoesNotStopItsOwnTypeOverTheSamePaymentType() {
        // The shipped line merges in and cannot be removed; it names nothing, so there is no wrong name to prevent
        MethodsProperties p = bind(schoolFeesOver("SG_FAMILY_ALLOWANCE", Map.of("channel-types.FAMILY_ALLOWANCE", "SG_FAMILY_ALLOWANCE",
                "names.FAMILY_ALLOWANCE", "Family allowance")));
        assertThat(p.nameOfPaymentType("SG_FAMILY_ALLOWANCE")).isEqualTo("School fees");
    }
}
