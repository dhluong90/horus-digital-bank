package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** #329: a batch of 10 decisions to a payments that answers in at most 2 s + 10 s needs a lease of at least 10 x 12 s + 30 s = 150 s. */
class RuleDecisionPropertiesTest {

    static final Duration POST = Duration.ofSeconds(12);

    private static RuleDecisionProperties with(Duration lease) {
        return new RuleDecisionProperties(true, Duration.ofSeconds(2), 10, lease, Duration.ofSeconds(30), 8, Duration.ofSeconds(5),
                Duration.ofMinutes(10));
    }

    @Test
    void anUnsetLeaseCoversTheWorstCaseBatch() {
        assertThat(with(null).effectiveLease(POST)).isEqualTo(Duration.ofSeconds(150));
    }

    @Test
    void aLeaseAtLeastThatLongIsKept() {
        assertThat(with(Duration.ofMinutes(5)).effectiveLease(POST)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aLeaseShorterThanTheBatchNeedsStopsTheService() {
        assertThatThrownBy(() -> with(Duration.ofMinutes(1)).effectiveLease(POST)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("shorter than batch-size 10");
    }
}
