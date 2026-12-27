package com.horus.bap.payments.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The time a bank sets for a block without approval: up to 72 hours (D-151). */
class BlockPropertiesTest {

    @Test
    void aBankMaySetUpToSeventyTwoHours() {
        assertThat(new BlockProperties(Duration.ofHours(72)).lapse()).isEqualTo(Duration.ofHours(72));
        for (Duration wrong : new Duration[] {null, Duration.ZERO, Duration.ofHours(-1), Duration.ofHours(72).plusSeconds(1)}) {
            assertThatThrownBy(() -> new BlockProperties(wrong)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
