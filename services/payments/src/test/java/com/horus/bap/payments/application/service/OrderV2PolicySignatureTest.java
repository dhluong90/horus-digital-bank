package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** #381 S2: the signature floor payments applies at {@code :authorise}, from the pay-step-up amount thresholds. */
class OrderV2PolicySignatureTest {

    final OrderV2Policy policy = new OrderV2Policy(Map.of("SG_FAST", "INSTANT", "OWN_TRANSFER", "INSTANT"), Set.of(), Map.of(),
            Duration.ofMinutes(15), Duration.ofSeconds(60), false, Duration.ofHours(2), Duration.ofMinutes(1),
            Map.of("SG_FAST", Money.of("SGD", "1000.00")));

    @Test
    void aFastPaymentOfSgd1000NeedsASignatureAndSgd999_99DoesNot() {
        assertThat(policy.signatureRequired("SG_FAST", Money.of("SGD", "1000.00"))).isTrue();
        assertThat(policy.signatureRequired("SG_FAST", Money.of("SGD", "999.99"))).isFalse();
    }

    @Test
    void anotherCurrencyThanTheFloorsNeedsASignature() {
        assertThat(policy.signatureRequired("SG_FAST", Money.of("USD", "1.00"))).isTrue();
    }

    @Test
    void aTypeWithoutAFloorIsLeftToTheOrchestrator() {
        assertThat(policy.signatureRequired("OWN_TRANSFER", Money.of("SGD", "50000.00"))).isFalse();
    }
}
