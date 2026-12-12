package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The mark of a used token must outlive the token by more than the 60 s skew the validator allows. */
class StartTokenPropertiesTest {

    @Test
    void aRetentionSkewAtOrAboveTwoMinutesIsAccepted() {
        assertThat(new StartTokenProperties(List.of("payments-bff-svc"), Duration.ofSeconds(120), Duration.ofSeconds(120)).retentionSkew())
                .isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void aRetentionSkewEqualToTheValidatorSkewIsRefusedAtStartup() {
        assertThatThrownBy(() -> new StartTokenProperties(List.of("payments-bff-svc"), Duration.ofSeconds(120), Duration.ofSeconds(60)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("retention-skew");
    }
}
