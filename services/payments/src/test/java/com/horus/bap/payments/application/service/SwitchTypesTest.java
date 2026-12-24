package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The names of a payment type as a bank configures them (#650). */
class SwitchTypesTest {

    private static final Set<String> TYPES = Set.of("SG_FAST", "SG_FAST_ACCOUNT", "SG_P2P");

    @Test
    void aBankTakesAPackagedNameAwayByMappingItToItself() {
        SwitchTypes packaged = new SwitchTypes(TYPES, Map.of("SG_FAST", "SG_FAST_ACCOUNT"), Set.of());
        assertThat(packaged.offered()).containsExactly("SG_FAST_ACCOUNT", "SG_P2P");

        SwitchTypes own = new SwitchTypes(TYPES, Map.of("SG_FAST", "SG_FAST"), Set.of());
        assertThat(own.offered()).containsExactly("SG_FAST", "SG_FAST_ACCOUNT", "SG_P2P");
        assertThat(own.canonical("SG_FAST")).isEqualTo("SG_FAST");
        assertThat(own.names("SG_FAST_ACCOUNT")).containsExactly("SG_FAST_ACCOUNT");
    }

    @Test
    void aNameOfATypeThatIsItselfAnotherNameStillStopsTheStart() {
        assertThatThrownBy(() -> new SwitchTypes(TYPES, Map.of("SG_FAST", "SG_FAST_ACCOUNT", "SG_FAST_ACCOUNT", "SG_P2P"), Set.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
